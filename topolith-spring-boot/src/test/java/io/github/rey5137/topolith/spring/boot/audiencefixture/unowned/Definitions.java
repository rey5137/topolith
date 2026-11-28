package io.github.rey5137.topolith.spring.boot.audiencefixture.unowned;

import io.github.rey5137.topolith.spring.boot.audiencefixture.outside.OutsideController;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class Definitions {
    @Bean
    OutsideController outsideController() {
        return new OutsideController();
    }
}
