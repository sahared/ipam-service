package com.sahared.ipam.allocator;

import com.sahared.ipam.config.IpamProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class AllocatorConfig {

    @Bean
    AllocatorStrategyType allocatorStrategyType(IpamProperties properties) {
        return properties.allocator().type();
    }

    @Bean
    AllocationAlgorithm allocationAlgorithm(AllocatorStrategyType type) {
        return switch (type) {
            case FIRST_FIT -> new FirstFitAllocationAlgorithm();
            case BUDDY -> new BuddyAllocationAlgorithm();
        };
    }
}
