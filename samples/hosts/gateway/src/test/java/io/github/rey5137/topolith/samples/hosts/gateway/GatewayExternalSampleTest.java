package io.github.rey5137.topolith.samples.hosts.gateway;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(classes = GatewayApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"topolith.modules.user.mode=internal", "topolith.modules.payment.mode=external",
                "topolith.modules.payment.remote.url=http://localhost:8081",
                "topolith.events.transport=mockedPaymentEvents"})
class GatewayExternalSampleTest extends GatewaySampleTest { }
