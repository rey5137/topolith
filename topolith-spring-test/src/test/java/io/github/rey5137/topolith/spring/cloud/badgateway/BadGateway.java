package io.github.rey5137.topolith.spring.cloud.badgateway;

/** Imports SCG Server MVC in spring.cloud, outside the gateway package: the rule must reject it (AC-BUILD-19). */
public class BadGateway {
    org.springframework.cloud.gateway.server.mvc.handler.GatewayRouterFunctions routes;
}
