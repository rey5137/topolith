package io.github.rey5137.topolith.spring.boot.fixture.generated;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class GeneratedController {
    @GetMapping("/generated-check")
    public String check() {
        return "active";
    }
}
