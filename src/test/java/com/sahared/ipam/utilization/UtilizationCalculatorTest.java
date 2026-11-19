package com.sahared.ipam.utilization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.sahared.ipam.cidr.Ipv4Cidr;
import java.util.List;
import org.junit.jupiter.api.Test;

class UtilizationCalculatorTest {

    @Test
    void emptyPoolIsZeroUtilizationAndZeroFragmentation() {
        Ipv4Cidr pool = Ipv4Cidr.parse("10.0.0.0/24");
        PoolUtilization util = UtilizationCalculator.compute(pool, List.of());

        assertThat(util.poolAddressCount()).isEqualTo(256);
        assertThat(util.allocatedAddressCount()).isZero();
        assertThat(util.freeAddressCount()).isEqualTo(256);
        assertThat(util.utilizationPercent()).isEqualTo(0.0);
        assertThat(util.largestFreeBlockAddresses()).isEqualTo(256);
        assertThat(util.largestFreeBlockPrefixLength()).isEqualTo(24);
        assertThat(util.largestFreeBlockCidr()).isEqualTo("10.0.0.0/24");
        assertThat(util.fragmentationIndex()).isEqualTo(0.0);
        assertThat(util.aboveThreshold(80.0)).isFalse();
    }

    @Test
    void halfAllocatedReportsFiftyPercent() {
        Ipv4Cidr pool = Ipv4Cidr.parse("10.0.0.0/24");
        PoolUtilization util = UtilizationCalculator.compute(
                pool, List.of(Ipv4Cidr.parse("10.0.0.0/25")));

        assertThat(util.allocatedAddressCount()).isEqualTo(128);
        assertThat(util.utilizationPercent()).isEqualTo(50.0);
        assertThat(util.largestFreeBlockAddresses()).isEqualTo(128);
        assertThat(util.largestFreeBlockPrefixLength()).isEqualTo(25);
        assertThat(util.largestFreeBlockCidr()).isEqualTo("10.0.0.128/25");
        assertThat(util.fragmentationIndex()).isEqualTo(0.0);
    }

    @Test
    void fragmentedGapsRaiseFragmentationIndex() {
        // /24 with two /26 allocations leaving two separate /26 free gaps (128 free total).
        Ipv4Cidr pool = Ipv4Cidr.parse("10.0.0.0/24");
        PoolUtilization util = UtilizationCalculator.compute(
                pool,
                List.of(
                        Ipv4Cidr.parse("10.0.0.0/26"),
                        Ipv4Cidr.parse("10.0.0.128/26")));

        assertThat(util.allocatedAddressCount()).isEqualTo(128);
        assertThat(util.freeAddressCount()).isEqualTo(128);
        assertThat(util.utilizationPercent()).isEqualTo(50.0);
        assertThat(util.largestFreeBlockAddresses()).isEqualTo(64);
        assertThat(util.fragmentationIndex()).isCloseTo(0.5, within(0.0001));
        assertThat(util.largestFreeBlockPrefixLength()).isEqualTo(26);
    }

    @Test
    void fullyAllocatedIsOneHundredPercentAndFragmentationOne() {
        Ipv4Cidr pool = Ipv4Cidr.parse("10.0.0.0/30");
        PoolUtilization util = UtilizationCalculator.compute(
                pool, List.of(Ipv4Cidr.parse("10.0.0.0/30")));

        assertThat(util.utilizationPercent()).isEqualTo(100.0);
        assertThat(util.freeAddressCount()).isZero();
        assertThat(util.largestFreeBlockAddresses()).isZero();
        assertThat(util.largestFreeBlockCidr()).isNull();
        assertThat(util.fragmentationIndex()).isEqualTo(1.0);
        assertThat(util.aboveThreshold(80.0)).isTrue();
    }

    @Test
    void eightyPercentThresholdCrossing() {
        // /24 pool: /25+/27+/28 = 128+32+16 = 176 → 68.75%; + aligned /27 at .192 → 208 → 81.25%
        Ipv4Cidr pool = Ipv4Cidr.parse("10.1.0.0/24");
        PoolUtilization below = UtilizationCalculator.compute(
                pool,
                List.of(
                        Ipv4Cidr.parse("10.1.0.0/25"),
                        Ipv4Cidr.parse("10.1.0.128/27"),
                        Ipv4Cidr.parse("10.1.0.160/28")));
        assertThat(below.utilizationPercent()).isLessThan(80.0);

        PoolUtilization above = UtilizationCalculator.compute(
                pool,
                List.of(
                        Ipv4Cidr.parse("10.1.0.0/25"),
                        Ipv4Cidr.parse("10.1.0.128/27"),
                        Ipv4Cidr.parse("10.1.0.160/28"),
                        Ipv4Cidr.parse("10.1.0.192/27")));
        assertThat(above.utilizationPercent()).isGreaterThanOrEqualTo(80.0);
        assertThat(above.aboveThreshold(80.0)).isTrue();
    }
}
