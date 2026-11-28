package io.github.rey5137.topolith.spring.boot;

import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import io.github.rey5137.topolith.core.Descriptors;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.spring.boot.errorfixture.host.ErrorHost;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.assertj.AssertableWebApplicationContext;
import org.springframework.boot.test.context.runner.ContextConsumer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.web.server.servlet.context.AnnotationConfigServletWebServerApplicationContext;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AudienceStartupTest {
    private static final String ROOT = "io.github.rey5137.topolith.spring.boot.audiencefixture.";
    @TempDir
    Path root;

    private void run(String fixture, Set<String> audiences, String mode,
            ContextConsumer<AssertableWebApplicationContext> check) throws Exception {
        descriptor(fixture, audiences);
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root)) {
            new WebApplicationContextRunner(AnnotationConfigServletWebServerApplicationContext::new)
                    .withClassLoader(loader).withUserConfiguration(ErrorHost.class)
                    .withPropertyValues("server.port=0", "spring.liquibase.enabled=false",
                            "topolith.modules.sample.mode=" + mode,
                            "topolith.modules.sample.remote.url=http://localhost:1")
                    .run(check);
        }
    }

    private void descriptor(String fixture, Set<String> audiences) throws IOException {
        Path file = root.resolve("META-INF/topolith/modules/sample.properties");
        Files.createDirectories(file.getParent());
        try (Writer out = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            Descriptors.write(ModuleDescriptor.builder("sample").packageName(ROOT + fixture)
                    .apiPackages(List.of(ROOT + fixture + ".api"))
                    .apiVersion("1.0.0").audiences(audiences).build(), out);
        }
        Path source = Path.of(java.net.URI.create(
                AudienceStartupTest.class.getProtectionDomain().getCodeSource().getLocation().toString()));
        Path relative = Path.of((ROOT + fixture).replace('.', '/'));
        try (var files = Files.walk(source.resolve(relative))) {
            for (Path entry : files.filter(Files::isRegularFile).toList()) {
                if (entry.getFileName().toString().equals("TestOnlyController.class")
                        || entry.getFileName().toString().equals("MissingDependency.class")) {
                    continue;
                }
                Path target = root.resolve(source.relativize(entry));
                Files.createDirectories(target.getParent());
                Files.copy(entry, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    @Test
    void ac_aud_24_ignores_classes_outside_the_descriptor_root() throws Exception {
        assertTrue(getClass().getClassLoader().getResource(
                (ROOT + "rootfilter.TestOnlyController").replace('.', '/') + ".class") != null);
        run("rootfilter", Set.of("module"), "internal", context -> assertNull(context.getStartupFailure()));
        assertFalse(Files.exists(root.resolve((ROOT + "rootfilter.TestOnlyController").replace('.', '/') + ".class")));
    }

    @Test
    void ac_aud_24_reads_the_descriptor_jar_root() throws Exception {
        descriptor("rootfilter", Set.of("module"));
        List<Path> entries;
        try (var files = Files.walk(root)) {
            entries = files.filter(Files::isRegularFile).toList();
        }
        Path jar = root.resolve("fixture.jar");
        try (var out = new java.util.jar.JarOutputStream(Files.newOutputStream(jar))) {
            Set<String> directories = new java.util.HashSet<>();
            for (Path entry : entries) {
                Path parent = root.relativize(entry).getParent();
                while (parent != null) {
                    String name = parent.toString().replace('\\', '/') + "/";
                    if (directories.add(name)) {
                        out.putNextEntry(new java.util.jar.JarEntry(name));
                        out.closeEntry();
                    }
                    parent = parent.getParent();
                }
                out.putNextEntry(new java.util.jar.JarEntry(root.relativize(entry).toString().replace('\\', '/')));
                Files.copy(entry, out);
                out.closeEntry();
            }
        }
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(jar)) {
            new ApplicationContextRunner().withClassLoader(loader).withUserConfiguration(ErrorHost.class)
                    .withPropertyValues("spring.liquibase.enabled=false", "topolith.modules.sample.mode=internal")
                    .run(context -> assertNull(context.getStartupFailure()));
        }
    }

    @Test
    void ac_aud_24_inherited_interface_precedes_superclass_and_matches_handler() throws Exception {
        run("hierarchy", Set.of("interface", "inherited", "base-own"), "internal",
                context -> assertNull(context.getStartupFailure()));
    }

    @Test
    void ac_aud_24_skips_classes_with_absent_optional_dependencies() throws Exception {
        descriptor("optional", Set.of("module"));
        try (FilteredClassLoader filtered = new FilteredClassLoader(ROOT + "optional");
                Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(filtered, root)) {
            new ApplicationContextRunner().withClassLoader(loader).withUserConfiguration(ErrorHost.class)
                    .withPropertyValues("spring.liquibase.enabled=false", "topolith.modules.sample.mode=internal")
                    .run(context -> assertNull(context.getStartupFailure()));
            Class<?> optional = Class.forName(ROOT + "optional.OptionalConfiguration", false, loader);
            assertThrows(NoClassDefFoundError.class, optional::getDeclaredMethods);
            Class<?> annotated = Class.forName(ROOT + "optional.BrokenAnnotatedClass", false, loader);
            assertThrows(NoClassDefFoundError.class, annotated::getDeclaredMethods);
            Class<?> inherited = Class.forName(ROOT + "optional.BrokenInheritedClass", false, loader);
            IllegalStateException failure = assertThrows(IllegalStateException.class,
                    () -> org.springframework.util.ReflectionUtils.getUniqueDeclaredMethods(inherited));
            assertTrue(failure.getCause() instanceof NoClassDefFoundError);
        }
    }

    @Test
    void ac_aud_01_declarations_replace_each_other_and_empty_opts_out() throws Exception {
        run("good", Set.of("package", "class", "meta", "mobile", "web"), "internal",
                context -> assertNull(context.getStartupFailure()));
    }

    @Test
    void ac_aud_01_invalid_name_fails_with_tl0050() throws Exception {
        run("badname", Set.of(), "internal", context -> LoopbackTest.fails(context.getStartupFailure(),
                TopolithCode.TL0050, "Invalid", "AlsoInvalid", "helper"));
    }

    @Test
    void ac_aud_01_invalid_class_and_package_names_fail_with_tl0050() throws Exception {
        run("badclass", Set.of(), "internal", context -> LoopbackTest.fails(context.getStartupFailure(),
                TopolithCode.TL0050, "BadClass"));
        run("badpackage", Set.of(), "internal", context -> LoopbackTest.fails(context.getStartupFailure(),
                TopolithCode.TL0050, "BadPackage"));
    }

    @Test
    void ac_aud_01_invalid_name_in_plain_application_context_fails_with_tl0050() throws Exception {
        descriptor("badname", Set.of());
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root)) {
            new ApplicationContextRunner().withClassLoader(loader).withUserConfiguration(ErrorHost.class)
                    .withPropertyValues("spring.liquibase.enabled=false", "topolith.modules.sample.mode=internal")
                    .run(context -> LoopbackTest.fails(context.getStartupFailure(), TopolithCode.TL0050, "Invalid"));
        }
    }

    @Test
    void ac_aud_01_invalid_name_without_spring_mvc_fails_with_tl0050() throws Exception {
        descriptor("badname", Set.of());
        try (FilteredClassLoader filtered = new FilteredClassLoader("org.springframework.web.servlet");
                Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(filtered, root)) {
            new ApplicationContextRunner().withClassLoader(loader).withUserConfiguration(ErrorHost.class)
                    .withPropertyValues("spring.liquibase.enabled=false", "topolith.modules.sample.mode=internal")
                    .run(context -> LoopbackTest.fails(context.getStartupFailure(), TopolithCode.TL0050, "Invalid"));
        }
    }

    @Test
    void ac_aud_03_non_handler_method_fails_with_tl0050() throws Exception {
        run("nonhandler", Set.of(), "internal", context -> LoopbackTest.fails(context.getStartupFailure(),
                TopolithCode.TL0050, "helper"));
    }

    @Test
    void ac_aud_03_package_without_handler_fails_with_tl0050() throws Exception {
        run("handlerfree", Set.of(), "internal", context -> LoopbackTest.fails(context.getStartupFailure(),
                TopolithCode.TL0050, "package", "no owned handler"));
    }

    @Test
    void ac_aud_03_controller_from_another_package_is_not_owned() throws Exception {
        run("unowned", Set.of(), "internal", context -> LoopbackTest.fails(context.getStartupFailure(),
                TopolithCode.TL0050, "OutsideController", "not owned"));
    }

    @Test
    void ac_aud_24_descriptor_mismatch_reports_both_sets() throws Exception {
        run("good", Set.of("wrong"), "internal", context -> LoopbackTest.fails(context.getStartupFailure(),
                TopolithCode.TL0060, "[wrong]", "[class, meta, mobile, package, web]"));
    }

    @Test
    void ac_aud_24_collects_descriptor_mismatch_with_placement_failure() throws Exception {
        run("nonhandler", Set.of("wrong"), "internal", context -> {
            var failure = LoopbackTest.failure(context.getStartupFailure());
            assertEquals(List.of(TopolithCode.TL0050, TopolithCode.TL0060),
                    failure.diagnostics().stream().map(d -> d.code()).distinct().toList());
            assertTrue(failure.getMessage().contains("helper"));
            assertTrue(failure.getMessage().contains("descriptor audiences [wrong] differ from class audiences []"));
        });
    }

    @Test
    void ac_aud_03_and_24_plain_context_checks_handlers_and_descriptor() throws Exception {
        for (String fixture : List.of("nonhandler", "handlerfree", "good")) {
            descriptor(fixture, fixture.equals("good") ? Set.of("wrong") : Set.of());
            try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root)) {
                new ApplicationContextRunner().withClassLoader(loader).withUserConfiguration(ErrorHost.class)
                        .withBean(RequestMappingHandlerMapping.class)
                        .withPropertyValues("spring.liquibase.enabled=false", "topolith.modules.sample.mode=internal")
                        .run(context -> LoopbackTest.fails(context.getStartupFailure(),
                                fixture.equals("good") ? TopolithCode.TL0060 : TopolithCode.TL0050,
                                fixture.equals("good") ? "wrong" : "handler"));
            }
        }
    }

    @Test
    void ac_aud_24_good_module_starts_without_mapping_or_with_proxy() throws Exception {
        descriptor("good", Set.of("package", "class", "meta", "mobile", "web"));
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root)) {
            new ApplicationContextRunner().withClassLoader(loader).withUserConfiguration(ErrorHost.class)
                    .withPropertyValues("spring.liquibase.enabled=false", "topolith.modules.sample.mode=internal")
                    .run(context -> {
                        assertNull(context.getStartupFailure());
                        assertTrue(java.lang.reflect.Proxy.isProxyClass(context.getBean(Runnable.class).getClass()));
                    });
        }
        try (FilteredClassLoader filtered = new FilteredClassLoader("org.springframework.web.servlet");
                Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(filtered, root)) {
            new ApplicationContextRunner().withClassLoader(loader).withUserConfiguration(ErrorHost.class)
                    .withPropertyValues("spring.liquibase.enabled=false", "topolith.modules.sample.mode=internal")
                    .run(context -> {
                        assertNull(context.getStartupFailure());
                        assertTrue(java.lang.reflect.Proxy.isProxyClass(context.getBean(Runnable.class).getClass()));
                    });
        }
    }

    @Test
    void ac_aud_24_inactive_profile_and_inherited_interface_audience_match_descriptor() throws Exception {
        run("profiled", Set.of("interface", "own", "profile"), "internal",
                context -> assertNull(context.getStartupFailure()));
    }

    @Test
    void ac_aud_03_host_controller_with_audience_fails_with_tl0050() throws Exception {
        descriptor("good", Set.of("package", "class", "meta", "mobile", "web"));
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root)) {
            new WebApplicationContextRunner(AnnotationConfigServletWebServerApplicationContext::new)
                    .withClassLoader(loader).withUserConfiguration(ErrorHost.class)
                    .withBean(HostAudienceController.class)
                    .withPropertyValues("server.port=0", "spring.liquibase.enabled=false",
                            "topolith.modules.sample.mode=internal")
                    .run(context -> LoopbackTest.fails(context.getStartupFailure(), TopolithCode.TL0050,
                            "HostAudienceController", "not owned"));
        }
    }

    @org.springframework.web.bind.annotation.RestController
    @io.github.rey5137.topolith.contract.Audience("admin")
    static class HostAudienceController {
        @org.springframework.web.bind.annotation.GetMapping("/host/audience")
        String route() {
            return "host";
        }
    }

    @Test
    void ac_aud_03_none_and_external_modules_are_not_checked() throws Exception {
        for (String mode : List.of("none", "external")) {
            run("badname", Set.of(), mode, context -> assertNull(context.getStartupFailure(), mode));
        }
    }

    @Test
    void ac_aud_03_none_and_external_modules_without_spring_mvc_are_not_checked() throws Exception {
        descriptor("badname", Set.of());
        try (FilteredClassLoader filtered = new FilteredClassLoader("org.springframework.web.servlet");
                Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(filtered, root)) {
            for (String mode : List.of("none", "external")) {
                new ApplicationContextRunner().withClassLoader(loader).withUserConfiguration(ErrorHost.class)
                        .withPropertyValues("spring.liquibase.enabled=false", "topolith.modules.sample.mode=" + mode,
                                "topolith.modules.sample.remote.url=http://localhost:1")
                        .run(context -> assertNull(context.getStartupFailure(), mode));
            }
        }
    }
}
