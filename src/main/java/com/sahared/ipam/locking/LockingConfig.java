package com.sahared.ipam.locking;

import com.sahared.ipam.config.IpamProperties;
import com.sahared.ipam.pool.PoolRepository;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

@Configuration
public class LockingConfig {

    @Bean
    AllocationLockStrategy allocationLockStrategy(
            IpamProperties properties,
            NamedParameterJdbcTemplate jdbc,
            PoolRepository poolRepository) {
        IpamProperties.Locking locking = properties.locking();
        return switch (locking.type()) {
            case ADVISORY -> new AdvisoryLockStrategy(jdbc);
            case PESSIMISTIC -> new PessimisticLockStrategy(poolRepository);
            case OPTIMISTIC -> new OptimisticLockStrategy(locking.optimisticMaxRetries());
        };
    }
}
