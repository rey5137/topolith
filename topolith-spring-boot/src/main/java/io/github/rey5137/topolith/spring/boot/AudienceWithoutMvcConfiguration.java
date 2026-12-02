package io.github.rey5137.topolith.spring.boot;

import java.util.ArrayList;
import java.util.List;

import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.spring.boot.internal.RecordedTopology;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingClass;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;

@Configuration(proxyBeanMethods = false)
@ConditionalOnMissingClass("org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping")
class AudienceWithoutMvcConfiguration {
    @Bean
    @Lazy(false)
    static SmartInitializingSingleton topolithAudienceWithoutMvc(ConfigurableListableBeanFactory beans) {
        return () -> {
            // Under AOT the build-time processor ran this scan; its recorded source root is gone (R-AOT-01).
            if (beans.containsSingleton(RecordedTopology.BEAN_NAME)) {
                return;
            }
            TopologyResolver.Resolution resolution = beans.getBean(TopologyResolver.RESOLUTION_BEAN,
                    TopologyResolver.Resolution.class);
            List<Diagnostic> problems = new ArrayList<>();
            AudienceClasses.check(resolution, beans.getBeanClassLoader(), problems);
            if (!problems.isEmpty()) {
                throw new TopolithException(problems);
            }
        };
    }
}
