package io.github.rey5137.topolith.spring.boot;

import java.io.IOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import javax.lang.model.element.Modifier;

import io.github.rey5137.topolith.core.Descriptors;
import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.spring.boot.internal.RecordedDescriptors;
import io.github.rey5137.topolith.spring.boot.internal.RecordedEntityClasses;
import io.github.rey5137.topolith.spring.boot.internal.RecordedTopology;
import io.github.rey5137.topolith.spring.boot.internal.RecordedTopology.ModuleConfig;

import org.springframework.aot.generate.ValueCodeGenerator;
import org.springframework.beans.factory.aot.BeanFactoryInitializationAotContribution;
import org.springframework.beans.factory.aot.BeanFactoryInitializationAotProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.util.ClassUtils;

/** Records the resolved topology rather than runtime endpoint settings (R-AOT-01). */
final class TopologyAotProcessor implements BeanFactoryInitializationAotProcessor, Ordered {
    @Override
    public int getOrder() {
        return HIGHEST_PRECEDENCE;
    }

    @Override
    public BeanFactoryInitializationAotContribution processAheadOfTime(ConfigurableListableBeanFactory factory) {
        if (!factory.containsSingleton(TopologyResolver.RESOLUTION_BEAN)) {
            return null;
        }
        TopologyResolver.Resolution resolution = factory.getBean(TopologyResolver.RESOLUTION_BEAN,
                TopologyResolver.Resolution.class);
        Environment environment = factory.getBean(Environment.class);
        boolean refreshAvailable = ClassUtils.isPresent("org.springframework.cloud.context.scope.refresh.RefreshScope",
                factory.getBeanClassLoader());
        if (environment.getProperty(AotTopologySettings.REFRESH, Boolean.class, refreshAvailable)) {
            throw new TopolithException(new Diagnostic(TopolithCode.TL0065,
                    "AOT processing requires '" + AotTopologySettings.REFRESH + "=false'.",
                    "Set " + AotTopologySettings.REFRESH + " to false before building the AOT host."));
        }
        RecordedTopology recorded = AotTopologySettings.capture(resolution, environment);
        DescriptorDiscovery.Found found = DescriptorDiscovery.discover(factory.getBeanClassLoader());
        RecordedDescriptors descriptors = capture(factory.getBeanClassLoader(), resolution, found);
        List<Diagnostic> problems = new ArrayList<>();
        AudienceClasses.check(resolution, factory.getBeanClassLoader(), problems);
        if (!problems.isEmpty()) {
            throw new TopolithException(problems);
        }
        Map<String, List<String>> entityClasses = factory.containsBeanDefinition("topolithEntityCheck")
                ? JpaModulesAutoConfiguration.entityClasses(resolution.topology(), factory.getBeanClassLoader(),
                        environment) : Map.of();
        AotTopologySettings.eagerLoad(environment, recorded);
        return (generation, code) -> {
            TopologyRuntimeHints.register(generation.getRuntimeHints(), factory.getBeanClassLoader(), resolution,
                    found, factory);
            ModuleConfig config = recorded.moduleConfig();
            if (!config.presence().isEmpty()) {
                generation.getGeneratedFiles().addResourceFile(NativeModuleConfiguration.MANIFEST,
                        new ByteArrayResource(NativeModuleConfiguration.write(factory.getBeanClassLoader(),
                                found.modules(), recorded, ModuleConfiguration.mainRoot(environment))));
                TopologyRuntimeHints.moduleConfiguration(generation.getRuntimeHints(), config);
            }
            ValueCodeGenerator values = ValueCodeGenerator.withDefaults();
            var initializer = code.getMethods().add("registerRecordedTopology", method -> method
                    .addModifiers(Modifier.PRIVATE, Modifier.STATIC)
                    .addParameter(DefaultListableBeanFactory.class, "beanFactory")
                    .addStatement("$T config = new $T($L, $L, $L, $L)", ModuleConfig.class, ModuleConfig.class,
                            values.generateCode(config.presence()), values.generateCode(config.candidates()),
                            values.generateCode(config.selectedModules()), values.generateCode(config.selected()))
                    .addStatement("$T topology = new $T($L, $L, $L, $L, $L, $L, $L, config)", RecordedTopology.class,
                            RecordedTopology.class, values.generateCode(recorded.modes()),
                            values.generateCode(recorded.exposed()), values.generateCode(recorded.audiences()),
                            values.generateCode(recorded.serviceIds()), values.generateCode(recorded.audiencePaths()),
                            values.generateCode(recorded.gateways()), values.generateCode(recorded.httpInterfaces()))
                    .addStatement("beanFactory.registerSingleton($S, topology)",
                            RecordedTopology.BEAN_NAME)
                    .addStatement("beanFactory.registerSingleton($S, new $T($L, $L, $L, $L))",
                            RecordedDescriptors.BEAN_NAME, RecordedDescriptors.class,
                            values.generateCode(descriptors.modules()), values.generateCode(descriptors.apis()),
                            values.generateCode(descriptors.importOwners()),
                            values.generateCode(descriptors.listed())));
            code.addInitializer(initializer.toMethodReference());
            if (!entityClasses.isEmpty()) {
                var entities = code.getMethods().add("registerRecordedEntityClasses", method -> method
                        .addModifiers(Modifier.PRIVATE, Modifier.STATIC)
                        .addParameter(DefaultListableBeanFactory.class, "beanFactory")
                        .addStatement("beanFactory.registerSingleton($S, new $T($L))",
                                RecordedEntityClasses.BEAN_NAME,
                                RecordedEntityClasses.class, values.generateCode(entityClasses)));
                code.addInitializer(entities.toMethodReference());
            }
        };
    }

    private static RecordedDescriptors capture(ClassLoader loader, TopologyResolver.Resolution resolution,
            DescriptorDiscovery.Found found) {
        Map<String, String> modules = new TreeMap<>();
        Map<String, String> apis = new TreeMap<>();
        Map<String, Set<String>> listed = new TreeMap<>();
        try {
            for (var module : found.modules()) {
                StringWriter content = new StringWriter();
                Descriptors.write(module, content);
                modules.put(module.source(), content.toString());
                if (resolution.topology().internal().contains(module.id())) {
                    listed.put(module.id(), ModuleDeclarations.listedForAot(loader, module));
                }
            }
            for (var api : found.apis()) {
                StringWriter content = new StringWriter();
                Descriptors.write(api, content);
                apis.put(api.source(), content.toString());
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return new RecordedDescriptors(modules, apis, found.importOwners(), listed);
    }
}
