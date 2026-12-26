package com.koshnarek.musecompanion;

import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;

class ModVersionTest {
    @Test
    void neverEmptyEvenWhenTheBuildResourceIsMissing() {
        assertFalse(ModVersion.get().isBlank());
    }
}
