package io.github.rey5137.topolith.spring.cloud.gateway.fixture.host;

import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Configuration;

/** A gateway host, in a package disjoint from every module. */
@Configuration(proxyBeanMethods = false)
@EnableAutoConfiguration
public class GatewayHost {
}
