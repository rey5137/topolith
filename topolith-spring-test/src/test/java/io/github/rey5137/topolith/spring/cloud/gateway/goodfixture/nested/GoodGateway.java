package io.github.rey5137.topolith.spring.cloud.gateway.goodfixture.nested;

/** Imports SCG Server MVC in a subpackage of the gateway base package: the rule must permit it (AC-BUILD-19). */
public class GoodGateway {
    org.springframework.cloud.gateway.server.mvc.handler.GatewayRouterFunctions routes;
}
