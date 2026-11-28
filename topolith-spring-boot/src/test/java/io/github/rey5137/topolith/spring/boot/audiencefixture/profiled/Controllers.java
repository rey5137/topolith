package io.github.rey5137.topolith.spring.boot.audiencefixture.profiled;

import io.github.rey5137.topolith.contract.Audience;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

public final class Controllers {
    private Controllers() {
    }

    interface Routes {
        @GetMapping("/interface")
        @Audience("interface")
        String inherited();

        @GetMapping("/replaced")
        @Audience("replaced")
        String replaced();
    }

    @RestController
    public static class Implementation implements Routes {
        public String inherited() {
            return "inherited";
        }

        @Audience("own")
        public String replaced() {
            return "own";
        }
    }

    @RestController
    @Profile("off")
    @Audience("profile")
    public static class Inactive {
        @GetMapping("/inactive")
        public String route() {
            return "inactive";
        }
    }
}
