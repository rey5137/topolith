package io.github.rey5137.topolith.spring.boot.audiencefixture.outside;

import io.github.rey5137.topolith.contract.Audience;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Audience("outside")
public class OutsideController {
    @GetMapping("/outside")
    public String route() {
        return "outside";
    }
}
