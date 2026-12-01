package io.github.rey5137.topolith.spring.boot;

import java.io.IOException;
import java.io.InputStream;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.rey5137.topolith.core.Descriptors;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.aot.test.generate.TestGenerationContext;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import org.springframework.context.aot.ApplicationContextAotGenerator;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.test.tools.CompileWithForkedClassLoader;
import org.springframework.core.test.tools.TestCompiler;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.context.support.GenericWebApplicationContext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@CompileWithForkedClassLoader
public class TopologyServletAotTest {
    @TempDir
    Path temp;

    @Test
    void ac_aot_15_generated_servlet_context_keeps_audience_security_matchers() throws IOException {
        Path root = Fixtures.dir(temp, "module");
        String modulePackage = Fixtures.BASE + ".aot";
        ModuleDeclarationsAotTest.declaration(root, modulePackage, "sample", Set.of());
        for (String name : List.of("AotModuleConfiguration", "AotModuleConfiguration$MobileController",
                "AotModuleConfiguration$PartnerController")) {
            String resource = modulePackage.replace('.', '/') + "/" + name + ".class";
            Path target = root.resolve(resource);
            Files.createDirectories(target.getParent());
            try (InputStream input = getClass().getClassLoader().getResourceAsStream(resource)) {
                Files.copy(input, target);
            }
        }
        Path descriptor = root.resolve("META-INF/topolith/modules/sample.properties");
        Files.createDirectories(descriptor.getParent());
        try (Writer writer = Files.newBufferedWriter(descriptor)) {
            Descriptors.write(ModuleDescriptor.builder("sample").packageName(modulePackage)
                    .apiPackages(List.of(modulePackage + ".api")).apiVersion("1.0.0")
                    .audiences(Set.of("mobile", "partner")).build(), writer);
        }
        Map<String, Object> settings = Map.of("topolith.modules.sample.mode", "internal",
                "spring.cloud.refresh.enabled", "false", "topolith.audiences.mobile.path", "/mobile",
                "topolith.audiences.partner.path", "/partner");
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root);
                GenericWebApplicationContext build = new GenericWebApplicationContext(new MockServletContext())) {
            build.setClassLoader(loader);
            build.getEnvironment().getPropertySources().addFirst(new MapPropertySource("build", settings));
            new AnnotatedBeanDefinitionReader(build).register(TopologyAotTest.Host.class);
            TestGenerationContext generation = new TestGenerationContext(TopologyServletAotTest.class);
            String initializer = new ApplicationContextAotGenerator().processAheadOfTime(build, generation)
                    .canonicalName();
            generation.writeGeneratedContent();
            TestCompiler.forSystem().with(generation).compile(compiled -> {
                new WebApplicationContextRunner(GenericWebApplicationContext::new).withClassLoader(loader)
                        .withSystemProperties("spring.aot.enabled=true")
                        .withInitializer(runtime -> {
                            runtime.getEnvironment().getPropertySources()
                                    .addFirst(new MapPropertySource("runtime", settings));
                            ApplicationContextInitializer<GenericWebApplicationContext> generated =
                                    compiled.getInstance(ApplicationContextInitializer.class, initializer);
                            generated.initialize((GenericWebApplicationContext) runtime);
                            assertFalse(runtime.getBeanFactory().containsSingleton(TopologyResolver.RESOLUTION_BEAN));
                            for (String audience : List.of("mobile", "partner")) {
                                assertTrue(runtime.containsBeanDefinition(
                                        "topolithAudienceRequestMatcher." + audience));
                            }
                        }).run(runtime -> {
                            assertNull(runtime.getStartupFailure(), () -> "" + runtime.getStartupFailure());
                            assertNotNull(runtime.getBean(TopologyResolver.RESOLUTION_BEAN));
                            for (String audience : List.of("mobile", "partner")) {
                                RequestMatcher matcher = runtime.getBean("topolithAudienceRequestMatcher." + audience,
                                        RequestMatcher.class);
                                assertEquals(audience, ((AudienceRequestMatcher) matcher).audience());
                            }
                        });
            });
        }
    }
}
