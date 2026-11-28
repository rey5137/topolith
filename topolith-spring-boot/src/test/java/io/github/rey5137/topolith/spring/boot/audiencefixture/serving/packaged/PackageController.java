package io.github.rey5137.topolith.spring.boot.audiencefixture.serving.packaged;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class PackageController {
    @GetMapping("/package")
    public String route() { return "package"; }
}
