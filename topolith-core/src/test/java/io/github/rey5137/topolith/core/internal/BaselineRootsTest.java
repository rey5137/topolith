package io.github.rey5137.topolith.core.internal;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BaselineRootsTest {
    @Test
    void ac_arch_15_ac_rep_38_accepts_the_modules_own_root() {
        assertTrue(BaselineRoots.accepts(true, true, () -> fail("Owner root needs no directory inspection")));
        assertTrue(BaselineRoots.accepts(true, false, () -> fail("Owner JAR needs no directory inspection")));
    }

    @Test
    void ac_arch_15_ac_rep_38_only_accepts_foreign_roots_that_are_descriptorless_directories() {
        assertTrue(BaselineRoots.accepts(false, true, () -> false));
        assertFalse(BaselineRoots.accepts(false, true, () -> true));
        assertFalse(BaselineRoots.accepts(false, false, () -> fail("Foreign JAR is never a resource directory")));
    }
}
