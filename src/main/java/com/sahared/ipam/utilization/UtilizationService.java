package com.sahared.ipam.utilization;

import com.sahared.ipam.allocation.AllocationRepository;
import com.sahared.ipam.cidr.Cidrs;
import com.sahared.ipam.cidr.IpFamily;
import com.sahared.ipam.cidr.Ipv4Cidr;
import com.sahared.ipam.cidr.Ipv6Cidr;
import com.sahared.ipam.metrics.IpamMetrics;
import com.sahared.ipam.pool.Pool;
import com.sahared.ipam.pool.PoolRepository;
import com.sahared.ipam.web.ApiException;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class UtilizationService {

    private final PoolRepository poolRepository;
    private final AllocationRepository allocationRepository;
    private final IpamMetrics metrics;
    private final Clock clock;

    public UtilizationService(
            PoolRepository poolRepository,
            AllocationRepository allocationRepository,
            IpamMetrics metrics,
            Clock clock) {
        this.poolRepository = poolRepository;
        this.allocationRepository = allocationRepository;
        this.metrics = metrics;
        this.clock = clock;
    }

    @Transactional
    public PoolUtilization forPool(UUID poolId) {
        Pool pool = poolRepository.findById(poolId)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND,
                        "Pool not found",
                        "No pool with id " + poolId));
        return computeAndObserve(pool);
    }

    @Transactional
    public PoolUtilization forPool(Pool pool) {
        return computeAndObserve(pool);
    }

    private PoolUtilization computeAndObserve(Pool pool) {
        allocationRepository.expireCooldown(pool.id(), clock.instant());
        List<String> occupying = allocationRepository.findOccupyingCidrs(pool.id());
        PoolUtilization util;
        if (Cidrs.familyOfCidr(pool.cidr()) == IpFamily.IPV6) {
            Ipv6Cidr poolCidr = Ipv6Cidr.parse(pool.cidr());
            List<Ipv6Cidr> occupied = occupying.stream().map(Ipv6Cidr::parse).toList();
            util = UtilizationCalculator.compute(poolCidr, occupied);
        } else {
            Ipv4Cidr poolCidr = Ipv4Cidr.parse(pool.cidr());
            List<Ipv4Cidr> occupied = occupying.stream().map(Ipv4Cidr::parse).toList();
            util = UtilizationCalculator.compute(poolCidr, occupied);
        }
        metrics.observeUtilization(pool.id(), pool.cidr(), util);
        return util;
    }
}
