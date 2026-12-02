package io.github.rey5137.topolith.events.good;

@org.springframework.boot.autoconfigure.AutoConfiguration
@org.springframework.boot.autoconfigure.condition.ConditionalOnClass(
        org.springframework.modulith.core.ApplicationModules.class)
public class GoodModulithConfiguration {
    org.springframework.modulith.core.ApplicationModules modules;
}
