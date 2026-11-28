package io.github.rey5137.topolith.spring.boot.audiencefixture.badname;

import io.github.rey5137.topolith.contract.Audience;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class BadController {
    @Audience("Invalid")
    @GetMapping("/bad-name")
    public String route() {
        return "bad";
    }

    @Audience("AlsoInvalid")
    public void helper() {
    }
}
