package com.sahared.ipam.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "ipam")
public record IpamProperties(String apiKey) {
}
