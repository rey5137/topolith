package io.github.rey5137.topolith.spring.cloud.gateway.fixture.plain;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** A plain module controller: no audience, no contract, mapped where the order module's client prefix lies. */
@RestController
public class PlainController {
    @GetMapping("/api/mobile/order/plain")
    public String plain() {
        return "plain";
    }
}
