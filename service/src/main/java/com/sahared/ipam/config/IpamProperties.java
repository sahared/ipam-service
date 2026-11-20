package com.sahared.ipam.config;

import com.sahared.ipam.allocator.AllocatorStrategyType;
import com.sahared.ipam.locking.LockStrategyType;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "ipam")
public record IpamProperties(String apiKey, Locking locking, Allocator allocator) {

    public IpamProperties {
        if (locking == null) {
            locking = Locking.defaults();
        }
        if (allocator == null) {
            allocator = Allocator.defaults();
        }
    }

    public record Locking(String strategy, Integer optimisticMaxRetries) {

        public Locking {
            if (strategy == null || strategy.isBlank()) {
                strategy = "advisory";
            }
            if (optimisticMaxRetries == null || optimisticMaxRetries < 1) {
                optimisticMaxRetries = 64;
            }
        }

        public static Locking defaults() {
            return new Locking("advisory", 64);
        }

        public LockStrategyType type() {
            return LockStrategyType.from(strategy);
        }
    }

    public record Allocator(String strategy) {

        public Allocator {
            if (strategy == null || strategy.isBlank()) {
                strategy = "first-fit";
            }
        }

        public static Allocator defaults() {
            return new Allocator("first-fit");
        }

        public AllocatorStrategyType type() {
            return AllocatorStrategyType.from(strategy);
        }
    }
}
