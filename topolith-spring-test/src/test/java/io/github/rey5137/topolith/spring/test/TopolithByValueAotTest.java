package io.github.rey5137.topolith.spring.test;

import fixture.invoice.InvoicesImpl;
import fixture.invoice.api.Invoice;
import fixture.invoice.api.Invoices;
import fixture.invoice.api.Line;
import io.github.rey5137.topolith.core.Mode;
import org.junit.jupiter.api.Test;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.test.generate.TestGenerationContext;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.aot.ApplicationContextAotGenerator;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.test.tools.CompileWithForkedClassLoader;
import org.springframework.core.test.tools.TestCompiler;
import org.springframework.test.context.BootstrapUtils;
import org.springframework.test.context.aot.AotContextLoader;
import org.springframework.test.util.AopTestUtils;

import static org.junit.jupiter.api.Assertions.*;

@CompileWithForkedClassLoader
class TopolithByValueAotTest {
    @Test
    @SuppressWarnings("unchecked")
    void ac_aot_15_by_value_survives_generated_test_context_loading() throws Exception {
        String previousAot = System.getProperty("spring.aot.enabled");
        ClassLoader original = Thread.currentThread().getContextClassLoader();
        try (var fixtures = FixtureLoader.create("by-value-descriptors/")) {
            Thread.currentThread().setContextClassLoader(fixtures);
            var configuration = BootstrapUtils
                    .resolveTestContextBootstrapper(AotScenario.class).buildMergedContextConfiguration();
            var loader = (AotContextLoader) configuration.getContextLoader();
            try (var build = (GenericApplicationContext)
                    loader.loadContextForAotProcessing(configuration, new RuntimeHints())) {
                var generation = new TestGenerationContext(TopolithByValueAotTest.class);
                String initializer = new ApplicationContextAotGenerator()
                        .processAheadOfTime(build, generation).canonicalName();
                generation.writeGeneratedContent();
                Thread.currentThread().setContextClassLoader(original);
                TestCompiler.forSystem().with(generation).compile(compiled -> {
                    Thread.currentThread().setContextClassLoader(fixtures);
                    System.setProperty("spring.aot.enabled", "true");
                    var generated = compiled.getInstance(ApplicationContextInitializer.class,
                            initializer);
                    try (var runtime = (ConfigurableApplicationContext)
                            assertDoesNotThrow(() -> loader.loadContextForAotRuntime(configuration, generated))) {
                        Invoices invoices = runtime.getBean(Invoices.class);
                        Invoice argument = invoice();
                        assertEquals(5, invoices.total(argument));
                        InvoicesImpl provider = AopTestUtils.getUltimateTargetObject(invoices);
                        assertNotSame(argument, provider.lastArgument);
                        assertNotSame(provider.held, invoices.held());
                        assertNotNull(runtime.getBean(ByValueRecorder.class));
                    }
                });
            }
        } finally {
            if (previousAot == null) {
                System.clearProperty("spring.aot.enabled");
            } else {
                System.setProperty("spring.aot.enabled", previousAot);
            }
            Thread.currentThread().setContextClassLoader(original);
        }
    }

    @TopolithByValue("invoice")
    @TopolithModuleMode(id = "invoice", mode = Mode.INTERNAL)
    @SpringBootTest(classes = TopolithTestModesTest.Host.class,
            properties = "spring.cloud.refresh.enabled=false")
    static class AotScenario { }

    private static Invoice invoice() { return new Invoice("first", new Line("a", 2), new Line("b", 3)); }
}
