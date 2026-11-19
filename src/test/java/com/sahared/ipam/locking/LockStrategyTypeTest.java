package com.sahared.ipam.locking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class LockStrategyTypeTest {

    @Test
    void fromParsesCaseInsensitiveAndDefaults() {
        assertThat(LockStrategyType.from(null)).isEqualTo(LockStrategyType.ADVISORY);
        assertThat(LockStrategyType.from("")).isEqualTo(LockStrategyType.ADVISORY);
        assertThat(LockStrategyType.from("advisory")).isEqualTo(LockStrategyType.ADVISORY);
        assertThat(LockStrategyType.from("Pessimistic")).isEqualTo(LockStrategyType.PESSIMISTIC);
        assertThat(LockStrategyType.from("OPTIMISTIC")).isEqualTo(LockStrategyType.OPTIMISTIC);
    }

    @Test
    void fromRejectsUnknown() {
        assertThatThrownBy(() -> LockStrategyType.from("serializable"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void advisoryKeysAreStableForSamePoolId() {
        UUID id = UUID.fromString("11111111-2222-3333-4444-555555555555");
        assertThat(AdvisoryLockStrategy.poolLockKey1(id))
                .isEqualTo(AdvisoryLockStrategy.poolLockKey1(id));
        assertThat(AdvisoryLockStrategy.poolLockKey2(id))
                .isEqualTo(AdvisoryLockStrategy.poolLockKey2(id));
    }
}
