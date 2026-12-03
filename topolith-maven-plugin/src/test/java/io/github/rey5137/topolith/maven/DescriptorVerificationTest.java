package io.github.rey5137.topolith.maven;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import javax.tools.ToolProvider;

import io.github.rey5137.topolith.core.ApiDescriptor;
import io.github.rey5137.topolith.core.Descriptors;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.processor.TopolithModuleProcessor;
import org.apache.maven.plugin.MojoFailureException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DescriptorVerificationTest {
    @TempDir
    Path temp;

    private Path compile(String directory, Map<String, String> sources, boolean generated, Path... dependencies)
            throws IOException {
        Path output = Files.createDirectories(temp.resolve(directory));
        List<Path> files = new ArrayList<>();
        for (var source : sources.entrySet()) {
            Path file = temp.resolve(directory + "-src").resolve(source.getKey());
            Files.createDirectories(file.getParent());
            Files.writeString(file, source.getValue());
            files.add(file);
        }
        var compiler = ToolProvider.getSystemJavaCompiler();
        try (var manager = compiler.getStandardFileManager(null, null, null)) {
            String classpath = System.getProperty("java.class.path");
            for (Path dependency : dependencies) {
                classpath += File.pathSeparator + dependency;
            }
            List<String> options = new ArrayList<>(List.of("-d", output.toString(), "-classpath", classpath));
            if (generated) {
                options.add("-Atopolith.apiVersion=1");
            } else {
                options.add("-proc:none");
            }
            var task = compiler.getTask(null, manager, null, options, null,
                    manager.getJavaFileObjectsFromPaths(files));
            if (generated) {
                task.setProcessors(List.of(new TopolithModuleProcessor()));
            }
            assertTrue(task.call(), "fixture compilation");
        }
        return output;
    }

    private ModuleDescriptor.Builder module() {
        return ModuleDescriptor.builder("user").packageName("example.user").apiVersion("1");
    }

    private void descriptor(Path output, ModuleDescriptor module) throws IOException {
        Path file = output.resolve("META-INF/topolith/modules/" + module.id() + ".properties");
        Files.createDirectories(file.getParent());
        try (var writer = Files.newBufferedWriter(file)) {
            Descriptors.write(module, writer);
        }
    }

    private VerifyMojo mojo(Path output, Path... dependencies) {
        VerifyMojo mojo = new VerifyMojo();
        mojo.classesDirectory = output.toFile();
        mojo.compileClasspathElements = new ArrayList<>(List.of(output.toString()));
        for (String entry : System.getProperty("java.class.path").split(File.pathSeparator)) {
            mojo.compileClasspathElements.add(entry);
        }
        for (Path dependency : dependencies) {
            mojo.compileClasspathElements.add(dependency.toString());
        }
        return mojo;
    }

    private void mismatch(VerifyMojo mojo, String field, String... details) {
        var failure = assertThrows(MojoFailureException.class, mojo::execute);
        assertTrue(failure.getMessage().contains("TL0066: Module 'user' field " + field + ":"), failure.getMessage());
        assertTrue(failure.getMessage().endsWith(
                "Update the descriptor or compiled classes so this field matches."), failure.getMessage());
        for (String detail : details) {
            assertTrue(failure.getMessage().contains(detail), failure.getMessage());
        }
    }

    private Map<String, String> contracts() {
        return Map.of("example/api/User.java", "package example.api; public interface User {}",
                "example/user/Handler.java",
                "package example.user; public class Handler implements example.api.User {}",
                "example/user/Unused.java", "package example.user; public class Unused {"
                        + " static { if (true) throw new IllegalStateException(\"must not load\"); } }");
    }

    @Test
    void ac_build_21_matching_hand_written_descriptor_passes_twice_without_loading_classes() throws Exception {
        Path output = compile("classes", contracts(), false);
        descriptor(output, module().apiPackages(Set.of("example.api"))
                .provides(Set.of("example.api.User")).build());
        VerifyMojo mojo = mojo(output);
        assertDoesNotThrow(mojo::execute);
        assertDoesNotThrow(mojo::execute);
    }

    @Test
    void ac_build_21_matching_generated_descriptor_passes() throws Exception {
        Map<String, String> sources = new java.util.HashMap<>(contracts());
        sources.putAll(controller());
        sources.put("example/user/Handler.java", sources.get("example/user/Handler.java")
                .replace("public class Handler {", "public class Handler implements example.api.User {"));
        sources.put("example/user/package-info.java", """
                @io.github.rey5137.topolith.annotation.TopolithModule(
                    id="user", api={"example.api"}, requires={"payment"})
                package example.user;
                """);
        Path output = compile("generated", sources, true);
        assertTrue(Files.isRegularFile(output.resolve("META-INF/topolith/modules/user.properties")));
        assertDoesNotThrow(mojo(output)::execute);
    }

    @Test
    void ac_build_22_package_mismatch_names_field() throws Exception {
        Path output = compile("classes", contracts(), false);
        descriptor(output, module().packageName("example.absent").build());
        mismatch(mojo(output), "package");
    }

    @Test
    void ac_build_22_provides_mismatch_names_field() throws Exception {
        Path output = compile("classes", contracts(), false);
        descriptor(output, module().apiPackages(Set.of("example.api")).build());
        mismatch(mojo(output), "provides", "example.api.User");
    }

    @Test
    void ac_build_22_requires_annotation_mismatch_names_field() throws Exception {
        Path output = compile("classes", Map.of("example/user/package-info.java", """
                @io.github.rey5137.topolith.annotation.TopolithModule(id="user", requires={"payment"})
                package example.user;
                """), false);
        descriptor(output, module().build());
        mismatch(mojo(output), "requires", "payment");
    }

    private Path dependency() throws IOException {
        Path dependency = compile("dependency", Map.of("example/payment/api/Payment.java",
                "package example.payment.api; public interface Payment {}"), false);
        Path file = dependency.resolve("META-INF/topolith/apis/payment.properties");
        Files.createDirectories(file.getParent());
        try (var writer = Files.newBufferedWriter(file)) {
            Descriptors.write(ApiDescriptor.builder("payment").apiVersion("1")
                    .apiPackages(Set.of("example.payment.api")).provides(Set.of("example.payment.api.Payment"))
                    .build(), writer);
        }
        return dependency;
    }

    private Path consumer(Path dependency) throws IOException {
        return compile("consumer", Map.of("example/user/User.java", """
                package example.user;
                public class User {
                    public java.util.List<example.payment.api.Payment> payments;
                }
                """), false, dependency);
    }

    @Test
    void ac_build_22_requires_missing_owner_names_field_and_module() throws Exception {
        Path dependency = dependency();
        Path output = consumer(dependency);
        descriptor(output, module().build());
        mismatch(mojo(output, dependency), "requires", "missing module payment");
    }

    @Test
    void ac_build_21_requires_and_optional_allow_referenced_and_extra_entries() throws Exception {
        Path dependency = dependency();
        Path output = consumer(dependency);
        descriptor(output, module().requires(Set.of("payment", "extra")).build());
        assertDoesNotThrow(mojo(output, dependency)::execute);
        descriptor(output, module().optional(Set.of("payment", "extra")).build());
        assertDoesNotThrow(mojo(output, dependency)::execute);
    }

    @Test
    void ac_build_22_requires_reads_dependency_api_descriptors_from_jars() throws Exception {
        Path dependency = dependency();
        Path output = consumer(dependency);
        Path jar = temp.resolve("dependency.jar");
        try (var stream = new JarOutputStream(Files.newOutputStream(jar)); var files = Files.walk(dependency)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                stream.putNextEntry(new JarEntry(dependency.relativize(file).toString().replace(File.separator, "/")));
                Files.copy(file, stream);
                stream.closeEntry();
            }
        }
        descriptor(output, module().build());
        mismatch(mojo(output, jar), "requires", "missing module payment");
    }

    private Map<String, String> controller() {
        return Map.of("org/springframework/stereotype/Controller.java", """
                package org.springframework.stereotype;
                public @interface Controller {}
                """, "org/springframework/web/bind/annotation/RequestMapping.java", """
                package org.springframework.web.bind.annotation;
                public @interface RequestMapping {}
                """, "example/user/Handler.java", """
                package example.user;
                @org.springframework.stereotype.Controller
                @io.github.rey5137.topolith.contract.Audience("mobile")
                public class Handler {
                    @org.springframework.web.bind.annotation.RequestMapping
                    public void route() {}
                    @io.github.rey5137.topolith.contract.Audience("unused")
                    public void helper() {}
                }
                """);
    }

    @Test
    void ac_build_22_audiences_mismatch_names_field() throws Exception {
        Path output = compile("classes", controller(), false);
        descriptor(output, module().build());
        mismatch(mojo(output), "audiences", "mobile");
    }

    @Test
    void ac_build_21_audiences_matches_only_mapped_controller_methods() throws Exception {
        Path output = compile("classes", controller(), false);
        descriptor(output, module().audiences(Set.of("mobile")).build());
        assertDoesNotThrow(mojo(output)::execute);
    }

    @Test
    void ac_build_22_requires_finds_method_body_references() throws Exception {
        Path dependency = dependency();
        Path output = compile("body", Map.of("example/user/User.java", """
                package example.user;
                public class User {
                    public Object call() { return example.payment.api.Payment.class; }
                }
                """), false, dependency);
        descriptor(output, module().build());
        mismatch(mojo(output, dependency), "requires", "missing module payment");
    }

    @Test
    void ac_build_21_requires_matches_exact_api_packages() throws Exception {
        Path dependency = dependency();
        Path child = compile("child", Map.of("example/payment/api/child/Value.java",
                "package example.payment.api.child; public class Value {}"), false);
        Path output = compile("consumer", Map.of("example/user/User.java",
                "package example.user; public class User { public example.payment.api.child.Value value; }"),
                false, child);
        descriptor(output, module().build());
        assertDoesNotThrow(mojo(output, dependency, child)::execute);
    }

    @Test
    void ac_build_22_package_must_match_compiled_module_declaration() throws Exception {
        Path output = compile("classes", Map.of("example/user/package-info.java", """
                @io.github.rey5137.topolith.annotation.TopolithModule(id="user")
                package example.user;
                """, "example/other/Other.java", "package example.other; public class Other {}"), false);
        descriptor(output, module().packageName("example.other").build());
        mismatch(mojo(output), "package", "compiled declaration=example.user");
    }

    @Test
    void ac_build_22_provides_rejects_non_contract() throws Exception {
        Path output = compile("classes", contracts(), false);
        descriptor(output, module().apiPackages(Set.of("example.api"))
                .provides(Set.of("example.api.Missing")).build());
        mismatch(mojo(output), "provides", "example.api.Missing");
    }

    @Test
    void ac_build_21_provides_uses_most_derived_inherited_contract() throws Exception {
        Path output = compile("classes", Map.of(
                "example/api/Base.java", "package example.api; public interface Base {}",
                "example/api/User.java", "package example.api; public interface User extends Base {}",
                "example/user/BaseHandler.java", """
                package example.user;
                public abstract class BaseHandler implements example.api.User {}
                """, "example/user/Handler.java", "package example.user; public class Handler extends BaseHandler {}"),
                false);
        descriptor(output, module().apiPackages(Set.of("example.api"))
                .provides(Set.of("example.api.User")).build());
        assertDoesNotThrow(mojo(output)::execute);
    }

    @Test
    void ac_build_21_audiences_inherits_mapping_and_method_audience_over_class_and_package() throws Exception {
        Map<String, String> sources = new java.util.HashMap<>(controller());
        sources.put("example/user/Handler.java", """
                package example.user;
                @io.github.rey5137.topolith.contract.Audience("class")
                public class Handler implements Routes { public void route() {} }
                """);
        sources.put("example/user/Routes.java", """
                package example.user;
                @org.springframework.stereotype.Controller
                public interface Routes {
                    @org.springframework.web.bind.annotation.RequestMapping
                    @io.github.rey5137.topolith.contract.Audience("method")
                    void route();
                }
                """);
        sources.put("example/user/package-info.java", """
                @io.github.rey5137.topolith.contract.Audience("package")
                package example.user;
                """);
        Path output = compile("classes", sources, false);
        descriptor(output, module().audiences(Set.of("method")).build());
        assertDoesNotThrow(mojo(output)::execute);
    }

    @Test
    void ac_build_21_audiences_uses_package_fallback_and_composed_annotations() throws Exception {
        Map<String, String> sources = new java.util.HashMap<>(controller());
        sources.put("example/user/Handler.java", """
                package example.user;
                @Web
                public class Handler { @Route void route() {} }
                """);
        sources.put("example/user/Web.java", """
                package example.user;
                @org.springframework.stereotype.Controller
                public @interface Web {}
                """);
        sources.put("example/user/Route.java", """
                package example.user;
                @org.springframework.web.bind.annotation.RequestMapping
                public @interface Route {}
                """);
        sources.put("example/user/package-info.java", """
                @io.github.rey5137.topolith.contract.Audience("mobile")
                package example.user;
                """);
        Path output = compile("classes", sources, false);
        descriptor(output, module().audiences(Set.of("mobile")).build());
        assertDoesNotThrow(mojo(output)::execute);
    }

    @Test
    void ac_build_21_provides_allows_annotation_listed_factory_contract() throws Exception {
        Path output = compile("factory", Map.of(
                "example/api/User.java", "package example.api; public interface User {}",
                "example/user/package-info.java", """
                @io.github.rey5137.topolith.annotation.TopolithModule(
                    id="user", api={"example.api"}, provides={"example.api.User"})
                package example.user;
                """), true);
        assertDoesNotThrow(mojo(output)::execute);
    }

    @Test
    void ac_build_22_provides_rejects_invalid_annotation_listed_contract() throws Exception {
        Path output = compile("classes", Map.of("example/user/package-info.java", """
                @io.github.rey5137.topolith.annotation.TopolithModule(id="user", provides={"example.api.Missing"})
                package example.user;
                """), false);
        descriptor(output, module().apiPackages(Set.of("example.api"))
                .provides(Set.of("example.api.Missing")).build());
        mismatch(mojo(output), "provides", "not a compiled API contract: example.api.Missing");
    }

    @Test
    void ac_build_21_hand_written_factory_contract_needs_no_annotation() throws Exception {
        Path output = compile("classes", Map.of(
                "example/api/User.java", "package example.api; public interface User { void run(); }",
                "example/user/Factory.java", """
                package example.user;
                public class Factory { public example.api.User create() { return () -> {}; } }
                """), false);
        descriptor(output, module().apiPackages(Set.of("example.api"))
                .provides(Set.of("example.api.User")).build());
        assertDoesNotThrow(mojo(output)::execute);
    }

    @Test
    void ac_build_21_generated_descriptor_ignores_anonymous_and_local_implementations() throws Exception {
        Map<String, String> sources = new java.util.HashMap<>(controller());
        sources.remove("example/user/Handler.java");
        sources.put("example/user/Base.java", """
                package example.user;
                @org.springframework.stereotype.Controller
                public abstract class Base {
                    @org.springframework.web.bind.annotation.RequestMapping
                    @io.github.rey5137.topolith.contract.Audience("mobile")
                    public void route() {}
                }
                """);
        sources.put("example/user/Factory.java", """
                package example.user;
                public class Factory {
                    public Base anonymous() { return new Base() {}; }
                    public Base local() { class Local extends Base {} return new Local(); }
                }
                """);
        sources.put("example/user/package-info.java", """
                @io.github.rey5137.topolith.annotation.TopolithModule(id="user")
                package example.user;
                """);
        Path output = compile("invisible", sources, true);
        assertDoesNotThrow(mojo(output)::execute);
    }

    @Test
    void ac_build_21_hand_written_ignores_anonymous_and_local_contract_implementations() throws Exception {
        Path output = compile("invisible-contracts", Map.of(
                "example/api/User.java", "package example.api; public interface User {}",
                "example/user/Factory.java", """
                package example.user;
                public class Factory {
                    public example.api.User anonymous() { return new example.api.User() {}; }
                    public example.api.User local() {
                        class Local implements example.api.User {}
                        return new Local();
                    }
                }
                """), false);
        descriptor(output, module().apiPackages(Set.of("example.api")).build());
        assertDoesNotThrow(mojo(output)::execute);
    }

    @Test
    void ac_build_21_requires_ignores_references_outside_root_and_api() throws Exception {
        Path dependency = dependency();
        Path output = compile("multiple", Map.of(
                "example/user/User.java", "package example.user; public class User {}",
                "example/billing/Billing.java", """
                package example.billing;
                public class Billing { public example.payment.api.Payment payment; }
                """), false, dependency);
        descriptor(output, module().build());
        assertDoesNotThrow(mojo(output, dependency)::execute);
    }

    @Test
    void ac_build_22_requires_includes_api_packages_outside_root() throws Exception {
        Path dependency = dependency();
        Path output = compile("api-reference", Map.of(
                "example/user/User.java", "package example.user; public class User {}",
                "example/api/Api.java", """
                package example.api;
                public interface Api { example.payment.api.Payment payment(); }
                """), false, dependency);
        descriptor(output, module().apiPackages(Set.of("example.api"))
                .provides(Set.of("example.api.Api")).build());
        mismatch(mojo(output, dependency), "requires", "missing module payment");
    }

    @Test
    void ac_build_21_generated_descriptor_ignores_nonpublic_member_contracts() throws Exception {
        Path output = compile("members", Map.of(
                "example/api/Api.java", """
                package example.api;
                public class Api {
                    protected interface Hook {}
                    interface Hidden {}
                    public abstract static class Base implements Hook, Hidden {}
                }
                """,
                "example/user/Handler.java", """
                package example.user;
                public class Handler extends example.api.Api.Base {}
                """,
                "example/user/package-info.java", """
                @io.github.rey5137.topolith.annotation.TopolithModule(id="user", api={"example.api"})
                package example.user;
                """), true);
        assertDoesNotThrow(mojo(output)::execute);
    }

    @Test
    void ac_build_21_no_descriptor_is_a_noop() {
        assertDoesNotThrow(mojo(temp.resolve("missing"))::execute);
    }
    private Map<String, String> events() {
        return Map.of("example/api/Events.java", """
                package example.api;
                public class Events {
                    @io.github.rey5137.topolith.annotation.TopolithEvent
                    public record Created(String name) { }
                    public record Unmarked(String name) { }
                }
                """, "example/user/Module.java", "package example.user; public class Module {} ");
    }

    @Test
    void ac_build_23_publishes_mismatch_catches_missing_and_unmarked_events() throws Exception {
        Path output = compile("events", events(), false);
        descriptor(output, module().apiPackages(Set.of("example.api")).build());
        mismatch(mojo(output), "publishes", "example.api.Events$Created");
        descriptor(output, module().apiPackages(Set.of("example.api"))
                .publishes(Set.of("example.api.Events$Created", "example.api.Events$Unmarked")).build());
        mismatch(mojo(output), "publishes", "example.api.Events$Unmarked");
    }

    @Test
    void ac_build_23_matching_publishes_passes_repeatedly_and_reads_a_separate_api_jar() throws Exception {
        Path api = compile("events-api", events(), false);
        Path jar = temp.resolve("events-api.jar");
        try (var stream = new JarOutputStream(Files.newOutputStream(jar)); var files = Files.walk(api)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                stream.putNextEntry(new JarEntry(api.relativize(file).toString().replace(File.separator, "/")));
                Files.copy(file, stream);
                stream.closeEntry();
            }
        }
        Path output = compile("events-impl", Map.of("example/user/Module.java",
                "package example.user; public class Module {}"), false, jar);
        descriptor(output, module().apiPackages(Set.of("example.api"))
                .publishes(Set.of("example.api.Events$Created")).build());
        VerifyMojo check = mojo(output, jar);
        assertDoesNotThrow(check::execute);
        assertDoesNotThrow(check::execute);
        descriptor(output, module().apiPackages(Set.of("example.api")).build());
        mismatch(check, "publishes", "example.api.Events$Created");
    }

    @Test
    void ac_evt_03_publishes_entry_with_a_disallowed_kind_fails_with_tl0068() throws Exception {
        Path output = compile("event-kinds", Map.of("example/api/Kinds.java", """
                package example.api;
                public class Kinds {
                    public interface Contract { }
                    public @interface Marker { }
                    public enum Kind { ONE }
                    public abstract static class Base { }
                    public static class Open { }
                    public final class Inner { }
                    @io.github.rey5137.topolith.annotation.TopolithEvent public record Valid(String name) { }
                    public static final class Closed { }
                    static void method() { final class Local { } }
                }
                """, "example/user/Module.java", "package example.user; public class Module {}"), false);
        Map<String, String> reasons = Map.of("Contract", "an interface", "Marker", "an annotation", "Kind", "an enum",
                "Base", "an abstract class", "Open", "a non-final class", "Inner", "an inner class",
                "1Local", "a local or anonymous class");
        for (var reason : reasons.entrySet()) {
            String name = "example.api.Kinds$" + reason.getKey();
            descriptor(output, module().apiPackages(Set.of("example.api"))
                    .publishes(Set.of("example.api.Kinds$Valid", name)).build());
            var failure = assertThrows(MojoFailureException.class, mojo(output)::execute);
            assertTrue(failure.getMessage().contains("TL0068: Event '" + name + "' in module 'user' is "
                    + reason.getValue() + "."), failure.getMessage());
        }
        descriptor(output, module().apiPackages(Set.of("example.api"))
                .publishes(Set.of("example.api.Kinds$Valid", "example.api.Kinds$Closed")).build());
        var closed = assertThrows(MojoFailureException.class, mojo(output)::execute);
        assertFalse(closed.getMessage().contains("TL0068"), closed.getMessage());
    }
}
