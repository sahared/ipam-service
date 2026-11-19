package com.sahared.ipam.config;

import com.sahared.ipam.locking.LockStrategyType;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "ipam")
public record IpamProperties(String apiKey, Locking locking) {

    public IpamProperties {
        if (locking == null) {
            locking = Locking.defaults();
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
}
