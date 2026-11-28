package io.github.rey5137.topolith.spring.boot.audiencefixture.badclass;

import io.github.rey5137.topolith.contract.Audience;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@Audience("BadClass")
@RestController
public class BadController {
    @GetMapping("/bad-class")
    public String route() {
        return "bad";
    }
}
