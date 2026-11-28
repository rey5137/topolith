package io.github.rey5137.topolith.spring.boot.audiencefixture.hierarchy;

import io.github.rey5137.topolith.contract.Audience;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

interface ConflictingRoute {
    @Audience("interface")
    void conflicting();
}

interface InheritedRoute {
    @Audience("inherited")
    void inherited();

    @Audience("interface-own")
    void declaredInBase();
}

class Base {
    @GetMapping("/conflicting")
    @Audience("base")
    public void conflicting() {
    }

    @GetMapping("/inherited")
    public void inherited() {
    }

    @GetMapping("/declared-in-base")
    @Audience("base-own")
    public void declaredInBase() {
    }
}

@RestController
class Controllers extends Base implements ConflictingRoute, InheritedRoute {
    @Override
    public void conflicting() {
    }
}
