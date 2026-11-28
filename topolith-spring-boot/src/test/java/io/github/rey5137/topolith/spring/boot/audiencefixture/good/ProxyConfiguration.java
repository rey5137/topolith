package io.github.rey5137.topolith.spring.boot.audiencefixture.good;

import org.springframework.aop.framework.ProxyFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class ProxyConfiguration {
    @Bean
    Runnable audienceProxyFixture() {
        ProxyFactory factory = new ProxyFactory();
        factory.setInterfaces(Runnable.class);
        factory.setTarget((Runnable) () -> { });
        return (Runnable) factory.getProxy();
    }
}
