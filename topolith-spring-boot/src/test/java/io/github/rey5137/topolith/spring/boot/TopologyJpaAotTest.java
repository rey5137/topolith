package io.github.rey5137.topolith.spring.boot;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.spring.boot.fixture.ledger.LedgerEntry;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.metamodel.ManagedType;
import jakarta.persistence.metamodel.Metamodel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.aot.test.generate.TestGenerationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.aot.ApplicationContextAotGenerator;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.test.tools.CompileWithForkedClassLoader;
import org.springframework.core.test.tools.TestCompiler;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@CompileWithForkedClassLoader
public class TopologyJpaAotTest {
    @TempDir
    Path temp;

    @Test
    void ac_mode_28_generated_context_checks_unmanaged_entities_without_package_scanning() throws IOException {
        generated("internal", 0);
    }

    @Test
    void ac_mode_28_generated_context_checks_managed_entities_without_package_scanning() throws IOException {
        generated("internal", 1);
    }

    @Test
    void ac_mode_28_generated_context_checks_duplicate_management_without_package_scanning() throws IOException {
        generated("internal", 2);
    }

    @Test
    void ac_mode_11_none_module_generates_no_entity_class_snapshot() throws IOException {
        generated("none", 0);
    }

    private void generated(String mode, int factories) throws IOException {
        Path root = Fixtures.dir(temp, "module");
        Fixtures.module(root, "ledger", Fixtures.LEDGER, java.util.List.of(Fixtures.LEDGER + ".api"));
        ModuleDeclarationsAotTest.declaration(root, Fixtures.LEDGER, "ledger", Set.of());
        String resource = LedgerEntry.class.getName().replace('.', '/') + ".class";
        Path target = root.resolve(resource);
        Files.createDirectories(target.getParent());
        try (InputStream input = getClass().getClassLoader().getResourceAsStream(resource)) {
            Files.copy(input, target);
        }
        Map<String, Object> settings = Map.of("topolith.modules.ledger.mode", mode,
                "spring.cloud.refresh.enabled", "false");
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root);
                AnnotationConfigApplicationContext build = new AnnotationConfigApplicationContext()) {
            build.setClassLoader(loader);
            build.getEnvironment().getPropertySources().addFirst(new MapPropertySource("build", settings));
            build.register(Host.class);
            TopologyResolver.resolve(build.getBeanFactory(), build.getEnvironment(), loader);
            TestGenerationContext generation = new TestGenerationContext(LedgerEntry.class);
            String initializer = new ApplicationContextAotGenerator().processAheadOfTime(build, generation)
                    .canonicalName();
            assertTrue(initializer.startsWith(LedgerEntry.class.getPackageName() + "."));
            generation.writeGeneratedContent();
            ClassLoader runtimeLoader = new ClassLoader(loader) {
                @Override
                public java.util.Enumeration<URL> getResources(String name) throws IOException {
                    if (name.startsWith(Fixtures.LEDGER.replace('.', '/') + "/")) {
                        throw new AssertionError("AOT runtime scanned entity classes: " + name);
                    }
                    return super.getResources(name);
                }
            };
            TestCompiler.forSystem().with(generation).compile(compiled -> {
                ApplicationContextRunner runner = new ApplicationContextRunner(GenericApplicationContext::new)
                        .withClassLoader(runtimeLoader).withInitializer(runtime -> {
                            runtime.getEnvironment().getPropertySources()
                                    .addFirst(new MapPropertySource("runtime", settings));
                            ApplicationContextInitializer<GenericApplicationContext> generated =
                                    compiled.getInstance(ApplicationContextInitializer.class, initializer);
                            generated.initialize((GenericApplicationContext) runtime);
                        });
                for (int i = 0; i < factories; i++) {
                    runner = runner.withBean("factory" + i, EntityManagerFactory.class, this::entityManagerFactory);
                }
                runner.run(runtime -> {
                    if (mode.equals("internal") && factories != 1) {
                        LoopbackTest.fails(runtime.getStartupFailure(), TopolithCode.TL0021,
                                LedgerEntry.class.getName(), factories == 0 ? "no entity-manager" : "2 entity-manager");
                    } else {
                        assertNull(runtime.getStartupFailure());
                        if (mode.equals("none")) {
                            assertFalse(runtime.getBeanFactory().containsSingleton("topolithRecordedEntityClasses"));
                        }
                    }
                });
            });
        }
    }

    private EntityManagerFactory entityManagerFactory() {
        ManagedType<?> entity = proxy(ManagedType.class, "getJavaType", LedgerEntry.class);
        Metamodel metamodel = proxy(Metamodel.class, "getManagedTypes", Set.of(entity));
        return proxy(EntityManagerFactory.class, "getMetamodel", metamodel);
    }

    private static <T> T proxy(Class<T> type, String getter, Object value) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (bean, method, args) -> {
            if (method.getName().equals(getter)) {
                return value;
            }
            return switch (method.getName()) {
                case "equals" -> bean == args[0];
                case "hashCode" -> System.identityHashCode(bean);
                case "toString" -> type.getSimpleName();
                default -> null;
            };
        }));
    }

    @Configuration(proxyBeanMethods = false)
    public static class Host {
        @Bean
        static JpaModulesAutoConfiguration.EntityCheck topolithEntityCheck(Environment environment) {
            return new JpaModulesAutoConfiguration.EntityCheck(environment);
        }
    }
}
