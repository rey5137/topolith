package io.github.rey5137.topolith.events;

import java.util.concurrent.CompletableFuture;

import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.spring.boot.EventTransport.Envelope;
import io.github.rey5137.topolith.spring.boot.TopolithAutoConfiguration;
import io.github.rey5137.topolith.spring.boot.internal.EventExternalizationSource;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.modulith.events.EventExternalizationConfiguration;
import org.springframework.modulith.events.core.EventPublicationRegistry;
import org.springframework.modulith.events.core.EventPublicationRepository;
import org.springframework.modulith.events.support.EventExternalizerModuleListener;
import org.springframework.modulith.events.support.EventExternalizationTransport;

@AutoConfiguration(after = TopolithAutoConfiguration.class,
        beforeName = "org.springframework.modulith.events.config.EventExternalizationAutoConfiguration")
@ConditionalOnClass({EventExternalizationConfiguration.class, EventPublicationRegistry.class})
@Incubating
public class TopolithModulithAutoConfiguration {
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBean(EventExternalizationSource.class)
    static class Adapter {
        @Bean TopolithEventExternalization topolithEventExternalization(EventExternalizationSource source) {
            return new TopolithEventExternalization(source);
        }

        @Bean EventExternalizationConfiguration topolithEventExternalizationConfiguration(
                TopolithEventExternalization hook) {
            return hook.configuration();
        }

        // Register one provider, then validate a host replacement explicitly; never choose between beans silently.
        @Bean static Registration topolithExternalizationConfigurationRegistration() {
            return new Registration();
        }

        static final class Registration implements BeanFactoryPostProcessor,
                org.springframework.core.PriorityOrdered {
            @Override public int getOrder() { return HIGHEST_PRECEDENCE; }

            @Override public void postProcessBeanFactory(ConfigurableListableBeanFactory beans) {
                var names = beans.getBeanNamesForType(EventExternalizationConfiguration.class, false, false);
                // AOT already removed disabled definitions when it recorded this configuration.
                if (!beans.getBean(EventExternalizationSource.class).enabled() && names.length == 1
                        && names[0].equals("topolithEventExternalizationConfiguration")
                        && beans.containsBeanDefinition("topolithEventExternalizer")) {
                    ((BeanDefinitionRegistry) beans).removeBeanDefinition("topolithEventExternalizer");
                }
                if (names.length > 1 && beans.containsBeanDefinition("topolithEventExternalizationConfiguration")) {
                    ((BeanDefinitionRegistry) beans).removeBeanDefinition("topolithEventExternalizationConfiguration");
                }
                if (names.length > 2) {
                    throw new TopolithException(new Diagnostic(TopolithCode.TL0075,
                            "Conflicting event externalization configurations: " + java.util.Arrays.toString(names),
                            "Supply one configuration composed with TopolithEventExternalization.compose(host)."));
                }
            }
        }

        @Bean EventExternalizerModuleListener topolithEventExternalizer(EventExternalizationSource source,
                TopolithEventExternalization hook, ConfigurableListableBeanFactory beans) {
            var configurations = beans.getBeansOfType(EventExternalizationConfiguration.class);
            if (configurations.size() != 1 || !hook.owns(configurations.values().iterator().next())) {
                throw new TopolithException(new Diagnostic(TopolithCode.TL0075,
                        "Conflicting event externalization configuration: " + configurations.keySet(),
                        "Compose the host configuration with TopolithEventExternalization.compose(host)."));
            }
            if (beans.getBeanNamesForType(EventPublicationRegistry.class).length != 1
                    || beans.getBeanNamesForType(EventPublicationRepository.class).length != 1) {
                throw new TopolithException(new Diagnostic(TopolithCode.TL0074,
                        "Internal publishers " + source.publishingModules()
                                + "; known listeners " + source.listeningModules()
                                + " require a persistent Event Publication Registry.",
                        "Configure a persistent Modulith EventPublicationRepository and EventPublicationRegistry."));
            }
            return new EventExternalizerModuleListener(configurations.values().iterator().next(), (event, target) -> {
                if (!(event instanceof Envelope envelope)) {
                    return beans.getBean(EventExternalizationTransport.class).externalize(event, target);
                }
                var completed = new CompletableFuture<Void>();
                try {
                    source.transport().send(target.getTarget(), envelope).whenComplete((ignored, failure) -> {
                        if (failure == null) { completed.complete(null); }
                        else { completed.completeExceptionally(failure); }
                    });
                } catch (RuntimeException failure) {
                    completed.completeExceptionally(failure);
                }
                return completed;
            }, beans);
        }
    }
}
