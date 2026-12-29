package io.github.rey5137.topolith.contract;

import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NameContractTest {
    @AutoConfiguration(afterName = "org.springframework.boot.amqp.autoconfigure.RabbitAutoConfiguration")
    static class OldOrder {
    }

    static class OldProperty {
        @ConditionalOnProperty(prefix = "server.error", name = "path")
        void errorPage() {
        }
    }

    @AutoConfiguration(beforeName = "org.springframework.boot.autoconfigure.AutoConfiguration")
    @ConditionalOnProperty(name = "spring.application.name")
    static class CurrentNames {
    }

    @ConditionalOnProperty(name = "sprng.data.x")
    static class MisspelledNamespace {
        String prefix() {
            return "spring.datasourc.";
        }
    }

    @ConditionalOnProperty(name = "spring.datasource")
    static class GroupCondition {}

    @org.springframework.boot.autoconfigure.data.ConditionalOnRepositoryType(store = "missing",
            type = org.springframework.boot.autoconfigure.data.RepositoryType.IMPERATIVE)
    static class UnknownStore {}

    static class Placeholder {
        @org.springframework.beans.factory.annotation.Value("${spring.missing.field:default}")
        String field;

        Placeholder(@org.springframework.beans.factory.annotation.Value("${spring.missing.parameter}") String value) {
        }
    }

    @java.lang.annotation.Target(java.lang.annotation.ElementType.RECORD_COMPONENT)
    @interface Key {
        String value();
    }

    record Component(@Key("${spring.missing.component}") String value) {

    }

    @Test
    void ac_build_38_reports_obsolete_names_with_the_declaring_class() throws IOException {
        var contract = new Contract(getClass().getClassLoader());
        for (Class<?> fixture : List.of(OldOrder.class, OldProperty.class, CurrentNames.class,
                MisspelledNamespace.class, GroupCondition.class, UnknownStore.class,
                Placeholder.class, Component.class)) {
            try (var in = fixture.getResourceAsStream("/" + fixture.getName().replace('.', '/') + ".class")) {
                contract.scan(in);
            }
        }
        assertEquals(Set.of(OldOrder.class.getName()
                + ": org.springframework.boot.amqp.autoconfigure.RabbitAutoConfiguration",
                OldProperty.class.getName() + ": server.error.path",
                MisspelledNamespace.class.getName() + ": sprng.data.x",
                MisspelledNamespace.class.getName() + ": spring.datasourc.",
                GroupCondition.class.getName() + ": spring.datasource",
                UnknownStore.class.getName() + ": spring.data.missing.repositories.type",
                Component.class.getName() + ": spring.missing.component",
                Placeholder.class.getName() + ": spring.missing.parameter",
                Placeholder.class.getName() + ": spring.missing.field"), contract.failures,
                "Fix detection of obsolete names and their declaring classes");
    }

    private static final Map<String, String> EXCEPTIONS = Map.ofEntries(
            Map.entry("local.server.port", "Boot publishes the bound port at runtime"),
            Map.entry("org.apache.catalina.core.DISPATCHER_TYPE", "Tomcat dispatcher type request attribute"),
            Map.entry("org.apache.catalina.core.DISPATCHER_REQUEST_PATH", "Tomcat dispatcher path request attribute"),
            Map.entry("org.springframework.cloud.bootstrap.BootstrapApplicationListener$",
                    "Prefix of Spring Cloud bootstrap listener nested class names"),
            Map.entry("spring.cloud.circuitbreaker.http-services.enabled",
                    "Spring Cloud Commons HTTP service circuit breaker condition without metadata"),
            Map.entry("spring.cloud.gateway.server.webmvc.enabled",
                    "Spring Cloud Gateway MVC activation condition without metadata"),
            Map.entry("spring.cloud.stream.kafka.default", "Kafka binder getDefaultsPrefix value"),
            Map.entry("spring.cloud.stream.rabbit.default", "Rabbit binder getDefaultsPrefix value"),
            Map.entry("management.observations.enable.topolith.module.call",
                    "Observation name in the management.observations.enable map"));

    @Test
    void ac_build_38_published_modules_use_supported_names() throws Exception {
        var contract = new Contract(getClass().getClassLoader());
        for (String anchor : List.of("spring.boot.TopolithAutoConfiguration", "events.TopolithAmqpAutoConfiguration",
                "spring.cloud.TopolithCloudAutoConfiguration", "spring.cloud.gateway.TopolithGatewayAutoConfiguration",
                "spring.test.TopolithPlacementTest", "tooling.internal.AdoptionMigrations",
                "maven.AdoptionMavenModel")) {
            contract.module("io.github.rey5137.topolith." + anchor);
        }
        System.out.println("Names: " + contract.classes.size() + " classes, " + contract.keys.size() + " keys");
        assertTrue(contract.failures.isEmpty(), () ->
                "Fix these names or add an exception with a reason for each valid undocumented name.\n"
                        + String.join("\n", contract.failures));
        assertEquals(EXCEPTIONS.keySet(), contract.used, "Remove unused name exceptions");
        for (String name : List.of("org.springframework.boot.rabbitmq.autoconfigure.RabbitAutoConfiguration",
                "org.springframework.boot.data.r2dbc.autoconfigure.DataR2dbcRepositoriesAutoConfiguration",
                "org.springframework.boot.data.mongodb.autoconfigure.DataMongoRepositoriesAutoConfiguration",
                "org.mybatis.spring.boot.autoconfigure.MybatisAutoConfiguration")) {
            assertTrue(contract.classes.contains(name), "Check scan coverage for " + name);
        }
        assertTrue(contract.keys.contains("spring.liquibase.change-log"),
                "Check property scanning for spring.liquibase.change-log");
    }

    private static class Contract {
        private static final Pattern CLASS = Pattern.compile("[a-z][\\w]*(?:\\.[a-z]\\w*)*\\.[A-Z][\\w$]*");
        private static final Pattern KEY = Pattern.compile(
                "(spring|server|management|logging|mybatis|resilience4j|local)\\.[\\w.-]+");
        private final ClassLoader loader;
        private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{([\\w.-]+)(?=[:}])");
        private final Set<String> properties = new HashSet<>();
        private final Set<String> supported = new HashSet<>();
        private final Set<String> removed = new HashSet<>();
        private final Set<String> failures = new TreeSet<>();

        private final Set<String> classes = new TreeSet<>();
        private final Set<String> keys = new TreeSet<>();
        private final Set<String> used = new HashSet<>();

        private void unsupported(String owner, String name) {
            if (EXCEPTIONS.containsKey(name)) {
                used.add(name);
            } else {
                failures.add(owner + ": " + name);
            }
        }

        void module(String anchor) throws Exception {
            String resource = anchor.replace('.', '/') + ".class";
            var url = loader.getResource(resource);
            assertNotNull(url, "Check the contract test dependency for " + anchor);
            int count = 0;
            if (url.openConnection() instanceof JarURLConnection connection) {
                connection.setUseCaches(false);
                try (var jar = connection.getJarFile()) {
                    for (var entry : jar.stream().filter(e -> e.getName().endsWith(".class")).toList()) {
                        try (var in = jar.getInputStream(entry)) {
                            scan(in);
                            count++;
                        }
                    }
                }
            } else {
                Path root = Path.of(url.toURI());
                for (String part : resource.split("/")) {
                    root = root.getParent();
                }
                try (var files = Files.walk(root)) {
                    for (Path file : files.filter(f -> f.toString().endsWith(".class")).toList()) {
                        try (var in = Files.newInputStream(file)) {
                            scan(in);
                            count++;
                        }
                    }
                }
            }
            assertTrue(count > 0, "Check the compiled module location for " + anchor);
        }

        Contract(ClassLoader loader) throws IOException {
            this.loader = loader;
            var json = JsonMapper.builder().build();
            for (String prefix : List.of("", "additional-")) {
                var urls = loader.getResources("META-INF/" + prefix + "spring-configuration-metadata.json");
                while (urls.hasMoreElements()) {
                    try (var in = urls.nextElement().openStream()) {
                        var metadata = json.readTree(in);
                        for (String section : List.of("properties", "groups")) {
                            for (var item : metadata.path(section)) {
                                String name = canonical(item.path("name").asString());
                                if ("error".equals(item.path("deprecation").path("level").asString(""))) {
                                    removed.add(name);
                                } else {
                                    supported.add(name);
                                    if ("properties".equals(section)) {
                                        properties.add(name);
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        private static String canonical(String name) {
            String kebab = name.replaceFirst("\\.$", "").replaceAll("([a-z0-9])([A-Z])", "$1-$2");
            return ConfigurationPropertyName.adapt(kebab, '.').toString();
        }

        void scan(InputStream in) throws IOException {
            var type = new ClassNode();
            new ClassReader(in).accept(type, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            String owner = type.name.replace('/', '.');
            annotations(owner, type.visibleAnnotations);
            annotations(owner, type.invisibleAnnotations);
            type.fields.forEach(field -> {
                constant(owner, field.value);
                annotations(owner, field.visibleAnnotations);
                annotations(owner, field.invisibleAnnotations);
            });
            if (type.recordComponents != null) {
                type.recordComponents.forEach(component -> {
                    annotations(owner, component.visibleAnnotations);
                    annotations(owner, component.invisibleAnnotations);
                });
            }
            for (var method : type.methods) {
                annotations(owner, method.visibleAnnotations);
                annotations(owner, method.invisibleAnnotations);
                parameters(owner, method.visibleParameterAnnotations);
                parameters(owner, method.invisibleParameterAnnotations);
                for (var instruction : method.instructions) {
                    if (instruction instanceof LdcInsnNode ldc) {
                        constant(owner, ldc.cst);
                    } else if (instruction instanceof InvokeDynamicInsnNode call) {
                        for (Object arg : call.bsmArgs) {
                            constant(owner, arg);
                        }
                    }
                }
            }
        }

        private void parameters(String owner, List<AnnotationNode>[] parameters) {
            if (parameters != null) {
                for (var parameter : parameters) {
                    annotations(owner, parameter);
                }
            }
        }

        private void annotations(String owner, List<AnnotationNode> annotations) {
            if (annotations == null) {
                return;
            }
            for (var annotation : annotations) {
                if (annotation.values == null) {
                    continue;
                }
                var values = annotation.values;
                boolean property = annotation.desc.endsWith("/ConditionalOnProperty;")
                        || annotation.desc.endsWith("/ConditionalOnBooleanProperty;");
                String prefix = "";
                for (int i = 0; property && i < values.size(); i += 2) {
                    if (values.get(i).equals("prefix")) {
                        prefix = values.get(i + 1).toString();
                    }
                }
                for (int i = 0; i < values.size(); i += 2) {
                    String key = values.get(i).toString();
                    Object value = values.get(i + 1);
                    for (Object entry : value instanceof List<?> list ? list : List.of(value)) {
                        if (entry instanceof AnnotationNode nested) {
                            annotations(owner, List.of(nested));
                        } else if (entry instanceof String name) {
                            if (key.equals("afterName") || key.equals("beforeName")
                                    || annotation.desc.endsWith("/ConditionalOnClass;") && key.equals("name")
                                    || annotation.desc.endsWith("/ConditionalOnMissingClass;") && key.equals("value")) {
                                checkClass(owner, name);
                            } else if (property && (key.equals("name") || key.equals("value"))) {
                                String full = prefix.isEmpty() ? name : prefix.replaceFirst("\\.$", "") + "." + name;
                                property(owner, full, true, false);
                            } else if (annotation.desc.endsWith("/ConditionalOnRepositoryType;")
                                    && key.equals("store")) {
                                property(owner, "spring.data." + name + ".repositories.type", true, false);
                            } else if (!property) {
                                constant(owner, name);
                            }
                        }
                    }
                }
            }
        }

        private void constant(String owner, Object value) {
            if (!(value instanceof String text)) {
                return;
            }
            var placeholders = PLACEHOLDER.matcher(text);
            while (placeholders.find()) {
                property(owner, placeholders.group(1), false, false);
            }
            String name = text.split("[\\x01\\x02]", 2)[0];
            if (KEY.matcher(name).matches()) {
                property(owner, name, false, name.endsWith(".") || !name.equals(text));
            } else if (CLASS.matcher(name).matches() && !name.startsWith("io.github.rey5137.topolith.")) {
                checkClass(owner, name);
            }
        }

        private void property(String owner, String name, boolean condition, boolean prefix) {
            if (condition ? name.startsWith("topolith.") : !KEY.matcher(name).matches()) {
                return;
            }
            keys.add(name);
            String key = canonical(name);
            String match = prefix && name.endsWith(".") ? key + "." : key;
            boolean exact = (condition ? properties : supported).contains(key);
            if (removed.contains(key) || !exact && !(prefix && supported.stream().anyMatch(k -> k.startsWith(match)))) {
                unsupported(owner, name);
            }
        }

        private void checkClass(String owner, String name) {
            classes.add(name);
            if (loader.getResource(name.replace('.', '/') + ".class") == null) {
                unsupported(owner, name);
            }
        }
    }
}
