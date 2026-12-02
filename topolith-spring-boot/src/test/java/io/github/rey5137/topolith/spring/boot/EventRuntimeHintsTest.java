package io.github.rey5137.topolith.spring.boot;

import java.io.StringWriter;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.rey5137.topolith.core.Descriptors;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.spring.boot.eventfixture.publisher.PublisherConfiguration;
import io.github.rey5137.topolith.spring.boot.eventfixture.publisher.api.Created;
import io.github.rey5137.topolith.spring.boot.internal.RecordedDescriptors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.test.generate.TestGenerationContext;
import org.springframework.aot.hint.predicate.RuntimeHintsPredicates;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.aot.ApplicationContextAotGenerator;
import org.springframework.core.env.MapPropertySource;

import static org.junit.jupiter.api.Assertions.*;

class EventRuntimeHintsTest {
    @TempDir Path root;

    @ParameterizedTest
    @ValueSource(strings = {"internal", "loopback", "external", "api-only"})
    void ac_aot_16_non_none_events_have_jackson_constructor_and_accessor_hints(String mode) throws Exception {
        RuntimeHints hints = hints(mode);
        var constructor = Created.class.getConstructor(String.class);
        assertTrue(RuntimeHintsPredicates.reflection().onConstructorInvocation(constructor).test(hints));
        assertTrue(RuntimeHintsPredicates.reflection().onMethodInvocation(Created.class, "name").test(hints));
        assertFalse(RuntimeHintsPredicates.reflection().onType(
                org.springframework.aot.hint.TypeReference.of("fixture.disabled.api.Missing")).test(hints));
    }

    @Test
    void ac_evt_06_ac_aot_16_none_events_contribute_no_hints_or_type_loading() throws Exception {
        RuntimeHints hints = hints("none");
        assertFalse(RuntimeHintsPredicates.reflection().onType(Created.class).test(hints));
        assertEquals(0, hints.reflection().typeHints().count());
    }

    @Test
    void ac_aot_16_recorded_descriptors_retain_event_metadata() throws Exception {
        ModuleDescriptor module = publisher();
        var descriptor = new StringWriter();
        var api = new StringWriter();
        Descriptors.write(module, descriptor);
        Descriptors.write(module.api(), api);
        var recorded = new RecordedDescriptors(Map.of("publisher.properties", descriptor.toString()),
                Map.of("publisher.properties", api.toString()), Map.of(), Map.of());
        var found = DescriptorDiscovery.recorded(recorded, getClass().getClassLoader());
        assertEquals(module.publishes(), found.modules().get(0).publishes());
        assertEquals(module.publishes(), found.apis().get(0).publishes());
        assertEquals(module.listens(), found.modules().get(0).listens());
    }

    private RuntimeHints hints(String mode) throws Exception {
        write(publisher(), !mode.equals("api-only"));
        write(ModuleDescriptor.builder("disabled").packageName("fixture.disabled")
                .apiPackages(List.of("fixture.disabled.api")).apiVersion("1.0.0")
                .publishes(Set.of("fixture.disabled.api.Missing")).build(), true);
        try (var loader = new Fixtures.RecordingLoader(root);
                var build = new AnnotationConfigApplicationContext()) {
            build.setClassLoader(loader);
            build.getEnvironment().getPropertySources().addFirst(new MapPropertySource("build", settings(mode)));
            var resolution = TopologyResolver.resolve(build.getBeanFactory(), build.getEnvironment(), loader);
            if (!mode.equals("none")) {
                var generation = new TestGenerationContext(EventRuntimeHintsTest.class);
                new ApplicationContextAotGenerator().processAheadOfTime(build, generation);
                generation.writeGeneratedContent();
                return generation.getRuntimeHints();
            }
            RuntimeHints hints = new RuntimeHints();
            TopologyRuntimeHints.register(hints, loader, resolution, DescriptorDiscovery.discover(loader),
                    build.getBeanFactory());
            return hints;
        }
    }

    private static Map<String, Object> settings(String mode) {
        Map<String, Object> settings = new java.util.HashMap<>();
        settings.put("topolith.modules.publisher.mode", mode.equals("api-only") ? "external" : mode);
        settings.put("topolith.modules.disabled.mode", "none");
        if (mode.equals("external") || mode.equals("api-only")) {
            settings.put("topolith.modules.publisher.remote.url", "http://localhost:8090");
        }
        return settings;
    }

    private static ModuleDescriptor publisher() {
        return ModuleDescriptor.builder("publisher").packageName(PublisherConfiguration.class.getPackageName())
                .apiPackages(List.of(Created.class.getPackageName())).apiVersion("1.0.0")
                .publishes(Set.of(Created.class.getName())).listens(Set.of("fixture.other.api.Changed")).build();
    }

    private void write(ModuleDescriptor module, boolean implementation) throws Exception {
        var api = new StringWriter();
        Descriptors.write(module.api(), api);
        Fixtures.resource(root, DescriptorDiscovery.APIS + module.id() + ".properties", api.toString());
        if (implementation) {
            var descriptor = new StringWriter();
            Descriptors.write(module, descriptor);
            Fixtures.resource(root, DescriptorDiscovery.MODULES + module.id() + ".properties", descriptor.toString());
            ModuleDeclarationsAotTest.declaration(root, module.packageName(), module.id(), Set.of());
        }
    }
}
