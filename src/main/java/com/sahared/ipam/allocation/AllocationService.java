package com.sahared.ipam.allocation;

import com.sahared.ipam.cidr.Ipv4Address;
import com.sahared.ipam.cidr.Ipv4Cidr;
import com.sahared.ipam.pool.Pool;
import com.sahared.ipam.pool.PoolRepository;
import com.sahared.ipam.web.ApiException;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AllocationService {

    private final AllocationRepository allocationRepository;
    private final PoolRepository poolRepository;

    public AllocationService(
            AllocationRepository allocationRepository,
            PoolRepository poolRepository) {
        this.allocationRepository = allocationRepository;
        this.poolRepository = poolRepository;
    }

    @Transactional
    public Allocation allocateByCidr(UUID poolId, CreateAllocationRequest request) {
        Pool pool = poolRepository.findById(poolId)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND,
                        "Pool not found",
                        "No pool with id " + poolId));

        Ipv4Cidr requested = Ipv4Cidr.parse(request.cidr());
        Ipv4Cidr poolCidr = Ipv4Cidr.parse(pool.cidr());
        String normalized = requested.toString();

        if (!poolCidr.contains(requested)) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "CIDR outside pool",
                    "Requested CIDR " + normalized + " is not contained in pool "
                            + pool.cidr());
        }

        try {
            return allocationRepository.insert(
                    poolId,
                    normalized,
                    request.owner().trim(),
                    blankToNull(request.reason()),
                    blankToNull(request.ticket()));
        } catch (DataIntegrityViolationException ex) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "Allocation overlap",
                    "Requested CIDR " + normalized
                            + " overlaps an existing allocation in this pool",
                    ex);
        }
    }

    public Optional<Allocation> findByIp(String ip) {
        Ipv4Address.parse(ip); // validate dotted-quad
        return allocationRepository.findActiveByIp(ip.trim());
    }

    private static String blankToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
