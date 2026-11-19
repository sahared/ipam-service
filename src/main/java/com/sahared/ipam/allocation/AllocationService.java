package com.sahared.ipam.allocation;

import com.sahared.ipam.cidr.FirstFitGapWalker;
import com.sahared.ipam.cidr.Ipv4Address;
import com.sahared.ipam.cidr.Ipv4Cidr;
import com.sahared.ipam.pool.Pool;
import com.sahared.ipam.pool.PoolRepository;
import com.sahared.ipam.web.ApiException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AllocationService {

    private final AllocationRepository allocationRepository;
    private final PoolRepository poolRepository;
    private final Clock clock;

    public AllocationService(
            AllocationRepository allocationRepository,
            PoolRepository poolRepository,
            Clock clock) {
        this.allocationRepository = allocationRepository;
        this.poolRepository = poolRepository;
        this.clock = clock;
    }

    @Transactional
    public AllocateResult allocate(
            UUID poolId,
            CreateAllocationRequest request,
            String idempotencyKey) {
        Pool pool = requirePool(poolId);
        String key = normalizeIdempotencyKey(idempotencyKey);

        if (key != null) {
            Optional<Allocation> existing =
                    allocationRepository.findByPoolAndIdempotencyKey(poolId, key);
            if (existing.isPresent()) {
                return new AllocateResult(existing.get(), true);
            }
        }

        boolean byCidr = hasText(request.cidr());
        boolean bySize = request.prefixLength() != null;
        if (byCidr == bySize) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid allocate request",
                    "Provide exactly one of cidr or prefixLength");
        }

        allocationRepository.advisoryLockPool(poolId);
        Instant now = clock.instant();
        allocationRepository.expireCooldown(poolId, now);

        if (key != null) {
            Optional<Allocation> existing =
                    allocationRepository.findByPoolAndIdempotencyKey(poolId, key);
            if (existing.isPresent()) {
                return new AllocateResult(existing.get(), true);
            }
        }

        String cidr = byCidr
                ? resolveExactCidr(pool, request.cidr())
                : resolveFirstFit(pool, request.prefixLength());

        try {
            Allocation created = allocationRepository.insert(
                    poolId,
                    cidr,
                    request.owner().trim(),
                    blankToNull(request.reason()),
                    blankToNull(request.ticket()),
                    key);
            return new AllocateResult(created, false);
        } catch (DuplicateKeyException ex) {
            return allocationRepository.findByPoolAndIdempotencyKey(poolId, key)
                    .map(a -> new AllocateResult(a, true))
                    .orElseThrow(() -> new ApiException(
                            HttpStatus.CONFLICT,
                            "Idempotency conflict",
                            "Idempotency-Key race could not be resolved",
                            ex));
        } catch (DataIntegrityViolationException ex) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "Allocation overlap",
                    "Requested CIDR " + cidr
                            + " overlaps an existing allocation in this pool",
                    ex);
        }
    }

    @Transactional
    public Allocation release(UUID allocationId) {
        Allocation current = allocationRepository.findById(allocationId)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND,
                        "Allocation not found",
                        "No allocation with id " + allocationId));

        if (!"ACTIVE".equals(current.status())) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "Already released",
                    "Allocation " + allocationId + " has status " + current.status());
        }

        Pool pool = requirePool(current.poolId());
        Instant now = clock.instant();
        String nextStatus;
        Instant reusableAfter;
        if (pool.cooldownSeconds() <= 0) {
            nextStatus = "RELEASED";
            reusableAfter = now;
        } else {
            nextStatus = "COOLING";
            reusableAfter = now.plusSeconds(pool.cooldownSeconds());
        }

        Allocation updated = allocationRepository.release(
                allocationId, nextStatus, now, reusableAfter);
        if (updated == null) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "Already released",
                    "Allocation " + allocationId + " is no longer ACTIVE");
        }
        return updated;
    }

    /**
     * Lists free half-open address ranges in the pool. Expires due cooldown rows
     * first so the listing matches what allocate-by-size would see.
     */
    @Transactional
    public List<FreeBlockResponse> freeBlocks(UUID poolId) {
        Pool pool = requirePool(poolId);
        allocationRepository.expireCooldown(poolId, clock.instant());
        Ipv4Cidr poolCidr = Ipv4Cidr.parse(pool.cidr());
        List<Ipv4Cidr> occupied = allocationRepository.findOccupyingCidrs(poolId).stream()
                .map(Ipv4Cidr::parse)
                .toList();
        return FirstFitGapWalker.freeRanges(poolCidr, occupied).stream()
                .map(FreeBlockResponse::from)
                .toList();
    }

    public Optional<Allocation> findByIp(String ip) {
        Ipv4Address.parse(ip);
        return allocationRepository.findActiveByIp(ip.trim());
    }

    private String resolveExactCidr(Pool pool, String cidrText) {
        Ipv4Cidr requested = Ipv4Cidr.parse(cidrText);
        Ipv4Cidr poolCidr = Ipv4Cidr.parse(pool.cidr());
        String normalized = requested.toString();
        if (!poolCidr.contains(requested)) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "CIDR outside pool",
                    "Requested CIDR " + normalized + " is not contained in pool "
                            + pool.cidr());
        }
        return normalized;
    }

    private String resolveFirstFit(Pool pool, int prefixLength) {
        Ipv4Cidr poolCidr = Ipv4Cidr.parse(pool.cidr());
        if (prefixLength < poolCidr.prefixLength() || prefixLength > 32) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "Invalid prefix length",
                    "prefixLength must be in [" + poolCidr.prefixLength() + ", 32]");
        }
        List<Ipv4Cidr> occupied = allocationRepository.findOccupyingCidrs(pool.id()).stream()
                .map(Ipv4Cidr::parse)
                .toList();
        return FirstFitGapWalker.findFirstFit(poolCidr, occupied, prefixLength)
                .map(Ipv4Cidr::toString)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.UNPROCESSABLE_ENTITY,
                        "Pool exhausted",
                        "No free aligned /" + prefixLength + " block in pool "
                                + pool.cidr()));
    }

    private Pool requirePool(UUID poolId) {
        return poolRepository.findById(poolId)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND,
                        "Pool not found",
                        "No pool with id " + poolId));
    }

    private static String normalizeIdempotencyKey(String key) {
        if (key == null) {
            return null;
        }
        String trimmed = key.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > 256) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid Idempotency-Key",
                    "Idempotency-Key must be at most 256 characters");
        }
        return trimmed;
    }

    private static boolean hasText(String value) {
        return value != null && !value.trim().isEmpty();
    }

    private static String blankToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
