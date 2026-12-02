package io.github.rey5137.topolith.events;

import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.spring.boot.TopolithAutoConfiguration;
import io.github.rey5137.topolith.spring.boot.internal.EventExternalizationSource;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingClass;
import org.springframework.context.annotation.Bean;

@AutoConfiguration(after = TopolithAutoConfiguration.class)
@ConditionalOnBean(EventExternalizationSource.class)
@ConditionalOnMissingClass("org.springframework.modulith.events.core.EventPublicationRegistry")
@Incubating
public class TopolithEventRegistryAutoConfiguration {
    @Bean SmartInitializingSingleton topolithMissingEventRegistry(EventExternalizationSource source) {
        return () -> {
            if (source.enabled()) {
                throw new TopolithException(new Diagnostic(TopolithCode.TL0074,
                        "Internal publishers " + source.publishingModules()
                                + "; known listeners " + source.listeningModules()
                                + " require a persistent Event Publication Registry; Spring Modulith is missing.",
                        "Configure a persistent Modulith EventPublicationRepository and EventPublicationRegistry."));
            }
        };
    }
}
