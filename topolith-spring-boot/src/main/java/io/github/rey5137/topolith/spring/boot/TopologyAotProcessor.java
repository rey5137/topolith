package io.github.rey5137.topolith.spring.boot;

import javax.lang.model.element.Modifier;

import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.spring.boot.internal.RecordedTopology;

import org.springframework.aot.generate.ValueCodeGenerator;
import org.springframework.beans.factory.aot.BeanFactoryInitializationAotContribution;
import org.springframework.beans.factory.aot.BeanFactoryInitializationAotProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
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
        AotTopologySettings.eagerLoad(environment, recorded);
        return (generation, code) -> {
            ValueCodeGenerator values = ValueCodeGenerator.withDefaults();
            var initializer = code.getMethods().add("registerRecordedTopology", method -> method
                    .addModifiers(Modifier.PRIVATE, Modifier.STATIC)
                    .addParameter(DefaultListableBeanFactory.class, "beanFactory")
                    .addStatement("$T topology = new $T($L, $L, $L, $L)", RecordedTopology.class,
                            RecordedTopology.class, values.generateCode(recorded.modes()),
                            values.generateCode(recorded.exposed()), values.generateCode(recorded.audiences()),
                            values.generateCode(recorded.serviceIds()))
                    .addStatement("beanFactory.registerSingleton($S, topology)",
                            RecordedTopology.BEAN_NAME));
            code.addInitializer(initializer.toMethodReference());
        };
    }
}
