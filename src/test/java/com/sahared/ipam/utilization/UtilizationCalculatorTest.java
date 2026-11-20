package com.sahared.ipam.utilization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.sahared.ipam.cidr.Ipv4Cidr;
import com.sahared.ipam.cidr.Ipv6Cidr;
import java.math.BigInteger;
import java.util.List;
import org.junit.jupiter.api.Test;

class UtilizationCalculatorTest {

    @Test
    void emptyPoolIsZeroUtilizationAndZeroFragmentation() {
        Ipv4Cidr pool = Ipv4Cidr.parse("10.0.0.0/24");
        PoolUtilization util = UtilizationCalculator.compute(pool, List.of());

        assertThat(util.poolAddressCount()).isEqualByComparingTo(BigInteger.valueOf(256));
        assertThat(util.allocatedAddressCount()).isEqualByComparingTo(BigInteger.ZERO);
        assertThat(util.freeAddressCount()).isEqualByComparingTo(BigInteger.valueOf(256));
        assertThat(util.utilizationPercent()).isEqualTo(0.0);
        assertThat(util.largestFreeBlockAddresses()).isEqualByComparingTo(BigInteger.valueOf(256));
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

        assertThat(util.allocatedAddressCount()).isEqualByComparingTo(BigInteger.valueOf(128));
        assertThat(util.utilizationPercent()).isEqualTo(50.0);
        assertThat(util.largestFreeBlockAddresses()).isEqualByComparingTo(BigInteger.valueOf(128));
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

        assertThat(util.allocatedAddressCount()).isEqualByComparingTo(BigInteger.valueOf(128));
        assertThat(util.freeAddressCount()).isEqualByComparingTo(BigInteger.valueOf(128));
        assertThat(util.utilizationPercent()).isEqualTo(50.0);
        assertThat(util.largestFreeBlockAddresses()).isEqualByComparingTo(BigInteger.valueOf(64));
        assertThat(util.fragmentationIndex()).isCloseTo(0.5, within(0.0001));
        assertThat(util.largestFreeBlockPrefixLength()).isEqualTo(26);
    }

    @Test
    void fullyAllocatedIsOneHundredPercentAndFragmentationOne() {
        Ipv4Cidr pool = Ipv4Cidr.parse("10.0.0.0/30");
        PoolUtilization util = UtilizationCalculator.compute(
                pool, List.of(Ipv4Cidr.parse("10.0.0.0/30")));

        assertThat(util.utilizationPercent()).isEqualTo(100.0);
        assertThat(util.freeAddressCount()).isEqualByComparingTo(BigInteger.ZERO);
        assertThat(util.largestFreeBlockAddresses()).isEqualByComparingTo(BigInteger.ZERO);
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

    @Test
    void ipv6Slash64PoolUsesBigIntegerCounts() {
        Ipv6Cidr pool = Ipv6Cidr.parse("2001:db8:1::/48");
        PoolUtilization empty = UtilizationCalculator.compute(pool, List.of());
        assertThat(empty.poolAddressCount())
                .isEqualByComparingTo(BigInteger.ONE.shiftLeft(80));
        assertThat(empty.utilizationPercent()).isEqualTo(0.0);

        PoolUtilization oneRack = UtilizationCalculator.compute(
                pool, List.of(Ipv6Cidr.parse("2001:db8:1::/64")));
        // one /64 out of /48 = 2^64 / 2^80 = 1/2^16
        assertThat(oneRack.allocatedAddressCount())
                .isEqualByComparingTo(BigInteger.ONE.shiftLeft(64));
        assertThat(oneRack.utilizationPercent()).isCloseTo(100.0 / 65536.0, within(0.0001));
        assertThat(oneRack.largestFreeBlockPrefixLength()).isEqualTo(49);
    }
}
