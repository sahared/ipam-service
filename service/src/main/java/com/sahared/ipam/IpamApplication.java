package com.sahared.ipam;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class IpamApplication {

    public static void main(String[] args) {
        SpringApplication.run(IpamApplication.class, args);
    }
}
