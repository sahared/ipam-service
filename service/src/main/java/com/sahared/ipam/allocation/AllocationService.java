package com.sahared.ipam.allocation;

import com.sahared.ipam.allocator.AllocationAlgorithm;
import com.sahared.ipam.audit.AuditEventType;
import com.sahared.ipam.audit.AuditService;
import com.sahared.ipam.cidr.Cidrs;
import com.sahared.ipam.cidr.FirstFitGapWalker;
import com.sahared.ipam.cidr.IpFamily;
import com.sahared.ipam.cidr.Ipv4Cidr;
import com.sahared.ipam.cidr.Ipv6Cidr;
import com.sahared.ipam.locking.AllocationLockStrategy;
import com.sahared.ipam.locking.OptimisticLockStrategy;
import com.sahared.ipam.metrics.IpamMetrics;
import com.sahared.ipam.pool.Pool;
import com.sahared.ipam.pool.PoolRepository;
import com.sahared.ipam.pool.PoolService;
import com.sahared.ipam.utilization.UtilizationService;
import com.sahared.ipam.web.ApiException;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class AllocationService {

    private final AllocationRepository allocationRepository;
    private final PoolRepository poolRepository;
    private final AllocationLockStrategy lockStrategy;
    private final AllocationAlgorithm allocationAlgorithm;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;
    private final AuditService auditService;
    private final IpamMetrics metrics;
    private final UtilizationService utilizationService;

    public AllocationService(
            AllocationRepository allocationRepository,
            PoolRepository poolRepository,
            AllocationLockStrategy lockStrategy,
            AllocationAlgorithm allocationAlgorithm,
            PlatformTransactionManager transactionManager,
            Clock clock,
            AuditService auditService,
            IpamMetrics metrics,
            UtilizationService utilizationService) {
        this.allocationRepository = allocationRepository;
        this.poolRepository = poolRepository;
        this.lockStrategy = lockStrategy;
        this.allocationAlgorithm = allocationAlgorithm;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.clock = clock;
        this.auditService = auditService;
        this.metrics = metrics;
        this.utilizationService = utilizationService;
    }

    /** Active locking strategy (for tests / diagnostics). */
    public AllocationLockStrategy lockStrategy() {
        return lockStrategy;
    }

    /** Active allocate-by-size algorithm (for tests / diagnostics). */
    public AllocationAlgorithm allocationAlgorithm() {
        return allocationAlgorithm;
    }

    /**
     * Allocate by CIDR or prefix length. Advisory/pessimistic run in one
     * transaction. Optimistic retries each candidate in a fresh transaction and
     * skips CIDRs that already hit GiST exclusion/deadlock (so losers do not
     * stampede the same first-fit block before the winner commits).
     */
    public AllocateResult allocate(
            UUID poolId,
            CreateAllocationRequest request,
            String idempotencyKey) {
        long start = System.nanoTime();
        try {
            AllocateResult result = doAllocate(poolId, request, idempotencyKey);
            metrics.recordAllocationSuccess(System.nanoTime() - start, result.replayed());
            if (!result.replayed()) {
                utilizationService.forPool(poolId);
            }
            return result;
        } catch (ApiException ex) {
            metrics.recordAllocationFailure(System.nanoTime() - start, ex.getTitle());
            throw ex;
        } catch (RuntimeException ex) {
            metrics.recordAllocationFailure(System.nanoTime() - start, "unexpected");
            throw ex;
        }
    }

    private AllocateResult doAllocate(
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

        if (bySize && lockStrategy.retriesOnExclusionConflict()) {
            return allocateOptimisticBySize(pool, request, key);
        }

        return transactionTemplate.execute(status -> lockStrategy.withPoolLock(
                poolId, () -> allocateUnderLock(pool, request, key, byCidr)));
    }

    private AllocateResult allocateOptimisticBySize(
            Pool pool, CreateAllocationRequest request, String key) {
        int maxAttempts = lockStrategy.maxExclusionRetries();
        Set<String> skipped = new LinkedHashSet<>();
        ExclusionConflictException lastConflict = null;

        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                Set<String> skipSnapshot = Set.copyOf(skipped);
                return transactionTemplate.execute(status -> lockStrategy.withPoolLock(
                        pool.id(),
                        () -> allocateOptimisticAttempt(pool, request, key, skipSnapshot)));
            } catch (ExclusionConflictException ex) {
                lastConflict = ex;
                skipped.add(ex.cidr());
                if (attempt < maxAttempts) {
                    OptimisticLockStrategy.backoffBeforeRetry(attempt);
                }
            }
        }

        throw new ApiException(
                HttpStatus.CONFLICT,
                "Allocation contention",
                "Optimistic allocate exhausted "
                        + maxAttempts
                        + " retries after GiST exclusion/deadlock conflicts on pool "
                        + pool.id()
                        + " (skipped " + skipped.size() + " candidates)",
                lastConflict);
    }

    private AllocateResult allocateOptimisticAttempt(
            Pool pool,
            CreateAllocationRequest request,
            String key,
            Set<String> skipped) {
        Instant now = clock.instant();
        allocationRepository.expireCooldown(pool.id(), now);

        if (key != null) {
            Optional<Allocation> existing =
                    allocationRepository.findByPoolAndIdempotencyKey(pool.id(), key);
            if (existing.isPresent()) {
                return new AllocateResult(existing.get(), true);
            }
        }

        String cidr = resolveBySize(pool, request.prefixLength(), skipped);
        try {
            return new AllocateResult(doInsert(pool.id(), cidr, request, key), false);
        } catch (DuplicateKeyException ex) {
            return resolveIdempotencyRace(pool.id(), key, ex);
        } catch (DataIntegrityViolationException | PessimisticLockingFailureException ex) {
            throw new ExclusionConflictException(cidr, ex);
        }
    }

    private AllocateResult allocateUnderLock(
            Pool pool,
            CreateAllocationRequest request,
            String key,
            boolean byCidr) {
        Instant now = clock.instant();
        allocationRepository.expireCooldown(pool.id(), now);

        if (key != null) {
            Optional<Allocation> existing =
                    allocationRepository.findByPoolAndIdempotencyKey(pool.id(), key);
            if (existing.isPresent()) {
                return new AllocateResult(existing.get(), true);
            }
        }

        if (byCidr) {
            return insertExact(pool, request, key);
        }
        return insertBySize(pool, request, key);
    }

    private AllocateResult insertExact(
            Pool pool, CreateAllocationRequest request, String key) {
        String cidr = resolveExactCidr(pool, request.cidr());
        try {
            return new AllocateResult(doInsert(pool.id(), cidr, request, key), false);
        } catch (DuplicateKeyException ex) {
            return resolveIdempotencyRace(pool.id(), key, ex);
        } catch (DataIntegrityViolationException ex) {
            throw overlapConflict(cidr, ex);
        }
    }

    private AllocateResult insertBySize(
            Pool pool, CreateAllocationRequest request, String key) {
        String cidr = resolveBySize(pool, request.prefixLength(), Set.of());
        try {
            return new AllocateResult(doInsert(pool.id(), cidr, request, key), false);
        } catch (DuplicateKeyException ex) {
            return resolveIdempotencyRace(pool.id(), key, ex);
        } catch (DataIntegrityViolationException ex) {
            throw overlapConflict(cidr, ex);
        }
    }

    private Allocation doInsert(
            UUID poolId, String cidr, CreateAllocationRequest request, String key) {
        Allocation created = allocationRepository.insert(
                poolId,
                cidr,
                request.owner().trim(),
                blankToNull(request.reason()),
                blankToNull(request.ticket()),
                key);
        auditService.record(
                AuditEventType.ALLOCATION_CREATED,
                poolId,
                created.id(),
                created.owner(),
                created.reason(),
                created.ticket(),
                "cidr=" + created.cidr());
        return created;
    }

    private AllocateResult resolveIdempotencyRace(
            UUID poolId, String key, DuplicateKeyException ex) {
        return allocationRepository.findByPoolAndIdempotencyKey(poolId, key)
                .map(a -> new AllocateResult(a, true))
                .orElseThrow(() -> new ApiException(
                        HttpStatus.CONFLICT,
                        "Idempotency conflict",
                        "Idempotency-Key race could not be resolved",
                        ex));
    }

    private static ApiException overlapConflict(String cidr, DataIntegrityViolationException ex) {
        return new ApiException(
                HttpStatus.CONFLICT,
                "Allocation overlap",
                "Requested CIDR " + cidr
                        + " overlaps an existing allocation in this pool",
                ex);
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
        auditService.record(
                AuditEventType.ALLOCATION_RELEASED,
                updated.poolId(),
                updated.id(),
                updated.owner(),
                updated.reason(),
                updated.ticket(),
                "status=" + updated.status() + " cidr=" + updated.cidr());
        metrics.recordRelease();
        utilizationService.forPool(pool);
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
        List<String> occupying = allocationRepository.findOccupyingCidrs(poolId);
        if (Cidrs.familyOfCidr(pool.cidr()) == IpFamily.IPV6) {
            Ipv6Cidr poolCidr = Ipv6Cidr.parse(pool.cidr());
            List<Ipv6Cidr> occupied = occupying.stream().map(Ipv6Cidr::parse).toList();
            return FirstFitGapWalker.freeRanges(poolCidr, occupied).stream()
                    .map(FreeBlockResponse::from)
                    .toList();
        }
        Ipv4Cidr poolCidr = Ipv4Cidr.parse(pool.cidr());
        List<Ipv4Cidr> occupied = occupying.stream().map(Ipv4Cidr::parse).toList();
        return FirstFitGapWalker.freeRanges(poolCidr, occupied).stream()
                .map(FreeBlockResponse::from)
                .toList();
    }

    public Optional<Allocation> findByIp(String ip) {
        Cidrs.normalizeAddress(ip);
        return allocationRepository.findActiveByIp(ip.trim());
    }

    public Optional<Allocation> findById(UUID id) {
        return allocationRepository.findById(id);
    }

    private String resolveExactCidr(Pool pool, String cidrText) {
        Cidrs.ParsedCidr poolCidr = Cidrs.parse(pool.cidr());
        Cidrs.ParsedCidr requested = Cidrs.parse(cidrText);
        PoolService.rejectMixedFamily(
                poolCidr.family(), requested.family(), pool.cidr(), requested.normalized());
        String normalized = requested.normalized();
        if (!poolCidr.contains(requested)) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "CIDR outside pool",
                    "Requested CIDR " + normalized + " is not contained in pool "
                            + pool.cidr());
        }
        return normalized;
    }

    private String resolveBySize(Pool pool, int prefixLength, Set<String> skipped) {
        IpFamily family = Cidrs.familyOfCidr(pool.cidr());
        int maxPrefix = family.maxPrefixLength();
        if (family == IpFamily.IPV6) {
            Ipv6Cidr poolCidr = Ipv6Cidr.parse(pool.cidr());
            if (prefixLength < poolCidr.prefixLength() || prefixLength > maxPrefix) {
                throw new ApiException(
                        HttpStatus.UNPROCESSABLE_ENTITY,
                        "Invalid prefix length",
                        "prefixLength must be in ["
                                + poolCidr.prefixLength()
                                + ", "
                                + maxPrefix
                                + "] for IPv6 pool");
            }
            List<Ipv6Cidr> occupied = allocationRepository.findOccupyingCidrs(pool.id()).stream()
                    .map(Ipv6Cidr::parse)
                    .toList();
            Set<Ipv6Cidr> skipCidrs = skipped.stream().map(Ipv6Cidr::parse).collect(
                    java.util.stream.Collectors.toCollection(LinkedHashSet::new));
            return allocationAlgorithm
                    .findFree(poolCidr, occupied, prefixLength, skipCidrs)
                    .map(Ipv6Cidr::toString)
                    .orElseThrow(() -> exhausted(pool, prefixLength));
        }

        Ipv4Cidr poolCidr = Ipv4Cidr.parse(pool.cidr());
        if (prefixLength < poolCidr.prefixLength() || prefixLength > maxPrefix) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "Invalid prefix length",
                    "prefixLength must be in ["
                            + poolCidr.prefixLength()
                            + ", "
                            + maxPrefix
                            + "]");
        }
        List<Ipv4Cidr> occupied = allocationRepository.findOccupyingCidrs(pool.id()).stream()
                .map(Ipv4Cidr::parse)
                .toList();
        Set<Ipv4Cidr> skipCidrs = skipped.stream().map(Ipv4Cidr::parse).collect(
                java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        return allocationAlgorithm
                .findFree(poolCidr, occupied, prefixLength, skipCidrs)
                .map(Ipv4Cidr::toString)
                .orElseThrow(() -> exhausted(pool, prefixLength));
    }

    private ApiException exhausted(Pool pool, int prefixLength) {
        return new ApiException(
                HttpStatus.UNPROCESSABLE_ENTITY,
                "Pool exhausted",
                "No free aligned /" + prefixLength + " block in pool "
                        + pool.cidr()
                        + " (allocator="
                        + allocationAlgorithm.type().configValue()
                        + ")");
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
