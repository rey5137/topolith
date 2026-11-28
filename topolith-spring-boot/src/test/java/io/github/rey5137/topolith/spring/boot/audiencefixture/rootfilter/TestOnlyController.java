package io.github.rey5137.topolith.spring.boot.audiencefixture.rootfilter;

import io.github.rey5137.topolith.contract.Audience;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@Profile("off")
@RestController
@Audience("test")
class TestOnlyController {
    @GetMapping("/test-only")
    void route() {
    }
}
