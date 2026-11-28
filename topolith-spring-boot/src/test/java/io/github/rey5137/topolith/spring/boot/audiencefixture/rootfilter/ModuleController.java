package io.github.rey5137.topolith.spring.boot.audiencefixture.rootfilter;

import io.github.rey5137.topolith.contract.Audience;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Audience("module")
class ModuleController {
    @GetMapping("/root-filter")
    void route() {
    }

    void localClassIsNotAHandler() {
        @RestController
        @Audience("local")
        class LocalController {
            @GetMapping("/local")
            void route() {
            }
        }
    }

    void anonymousClassIsNotAHandler() {
        new ModuleController() {
            @Override
            @Audience("anonymous")
            void route() {
            }
        };
    }
}
