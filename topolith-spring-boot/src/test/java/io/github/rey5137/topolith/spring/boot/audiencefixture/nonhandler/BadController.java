package io.github.rey5137.topolith.spring.boot.audiencefixture.nonhandler;

import io.github.rey5137.topolith.contract.Audience;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class BadController {
    @GetMapping("/route")
    public String route() {
        return "route";
    }

    @Audience("web")
    public void helper() {
    }
}
