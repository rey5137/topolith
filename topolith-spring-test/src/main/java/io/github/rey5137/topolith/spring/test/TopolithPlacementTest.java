package io.github.rey5137.topolith.spring.test;

import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.core.Mode;
import org.junit.jupiter.params.Parameter;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;

/**
 * Runs every test in a subclass with its named module internal and again loopback (R-TEST-05).
 * Use {@link #withPlacement(WebApplicationContextRunner)} to configure each test's listening servlet context;
 * the runner closes it after the test callback. Keep the subclass outside the module's package (TL0032).
 */
@Incubating
@ParameterizedClass(name = "{0}")
@EnumSource(value = Mode.class, names = {"INTERNAL", "LOOPBACK"})
public abstract class TopolithPlacementTest {
    private final String module;

    @Parameter
    private Mode placement;

    /** Names the one module whose placement varies; other modules keep the runner's explicit selections. */
    protected TopolithPlacementTest(String module) { this.module = module; }

    /** The placement of this invocation of the test class. */
    protected final Mode placement() { return placement; }

    /**
     * Selects the module's mode using the same properties as {@link TopolithModuleMode}.
     * The caller supplies a listening server, normally on port zero, and the rest of its host configuration.
     * Loopback clears stale remote URL and service-id settings, just as {@link TopolithTestModes} does.
     */
    protected final WebApplicationContextRunner withPlacement(WebApplicationContextRunner runner) {
        return runner.withPropertyValues(ModeProperties.of(module, placement.id(), null).entrySet().stream()
                .map(entry -> entry.getKey() + "=" + entry.getValue()).toArray(String[]::new));
    }
}
