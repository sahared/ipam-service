package com.sahared.ipam.locking;

import com.sahared.ipam.config.IpamProperties;
import com.sahared.ipam.pool.PoolRepository;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

@Configuration
public class LockingConfig {

    @Bean
    LockStrategyType lockStrategyType(IpamProperties properties) {
        return properties.locking().type();
    }

    @Bean
    AllocationLockStrategy allocationLockStrategy(
            LockStrategyType lockStrategyType,
            IpamProperties properties,
            NamedParameterJdbcTemplate jdbc,
            PoolRepository poolRepository) {
        return switch (lockStrategyType) {
            case ADVISORY -> new AdvisoryLockStrategy(jdbc);
            case PESSIMISTIC -> new PessimisticLockStrategy(poolRepository);
            case OPTIMISTIC -> new OptimisticLockStrategy(
                    properties.locking().optimisticMaxRetries());
        };
    }
}
