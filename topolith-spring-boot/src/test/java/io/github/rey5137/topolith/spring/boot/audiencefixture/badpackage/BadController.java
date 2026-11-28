package io.github.rey5137.topolith.spring.boot.audiencefixture.badpackage;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class BadController {
    @GetMapping("/bad-package")
    public String route() {
        return "bad";
    }
}
