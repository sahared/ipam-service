package com.sahared.ipam.allocator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class AllocatorStrategyTypeTest {

    @ParameterizedTest
    @CsvSource({
            "first-fit, FIRST_FIT",
            "FIRST_FIT, FIRST_FIT",
            "buddy, BUDDY",
            "BUDDY, BUDDY"
    })
    void fromParsesConfigValues(String raw, AllocatorStrategyType expected) {
        assertEquals(expected, AllocatorStrategyType.from(raw));
    }

    @Test
    void fromNullOrBlankDefaultsToFirstFit() {
        assertEquals(AllocatorStrategyType.FIRST_FIT, AllocatorStrategyType.from(null));
        assertEquals(AllocatorStrategyType.FIRST_FIT, AllocatorStrategyType.from("  "));
    }

    @Test
    void fromRejectsUnknown() {
        assertThrows(IllegalArgumentException.class, () -> AllocatorStrategyType.from("best-fit"));
    }

    @Test
    void configValueUsesKebabCase() {
        assertEquals("first-fit", AllocatorStrategyType.FIRST_FIT.configValue());
        assertEquals("buddy", AllocatorStrategyType.BUDDY.configValue());
    }
}
