package io.github.rey5137.topolith.spring.boot.audiencefixture.optional;

import io.github.rey5137.topolith.contract.Audience;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

class MissingDependency {
}

@Configuration
@ConditionalOnClass(name = "missing.optional.Library")
class OptionalConfiguration {
    MissingDependency optionalMethod() {
        return null;
    }
}

@Audience("unused")
class BrokenAnnotatedClass {
    MissingDependency optionalMethod() {
        return null;
    }
}

@Audience("unused")
class BrokenInheritedClass extends OptionalConfiguration {
}

@RestController
@Audience("module")
class OptionalController {
    @GetMapping("/optional")
    void route() {
    }
}
