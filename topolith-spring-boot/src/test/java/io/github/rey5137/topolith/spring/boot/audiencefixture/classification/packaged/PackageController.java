package io.github.rey5137.topolith.spring.boot.audiencefixture.classification.packaged;

import io.github.rey5137.topolith.spring.boot.audiencefixture.classification.api.Routes;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("package")
public class PackageController implements Routes {
    @Override
    @GetMapping("/contract")
    public String contract() {
        return "contract";
    }
}
