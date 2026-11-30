package io.github.rey5137.topolith.spring.test;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TopolithPlacementGuardTest {
    @Test
    void ac_test_30_a_base_without_a_module_id_is_rejected() {
        var failure = assertThrows(IllegalArgumentException.class, () -> new TopolithPlacementTest(null) { });
        assertTrue(failure.getMessage().contains("module"), failure.getMessage());
    }

    @Test
    void ac_test_30_a_base_without_junit_params_injection_names_the_missing_dependency() {
        // Without junit-jupiter-params the annotation is dropped and the placement is never injected.
        var base = new TopolithPlacementTest("order") { };
        var failure = assertThrows(IllegalStateException.class, () -> base.withPlacement(new WebApplicationContextRunner()));
        assertTrue(failure.getMessage().contains("org.junit.jupiter:junit-jupiter-params"), failure.getMessage());
    }
}
