package io.github.rey5137.topolith.spring.boot.audiencefixture.good;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import io.github.rey5137.topolith.contract.Audience;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

public final class Controllers {
    private Controllers() {
    }

    @RequestMapping(path = "/meta", method = RequestMethod.GET)
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    public @interface MetaGet {
    }

    public interface InheritedRoute {
        @GetMapping("/inherited")
        String inherited();
    }

    @RestController
    public static class PackageController {
        @GetMapping("/package")
        public String route() {
            return "package";
        }
    }

    @RestController
    @Audience("class")
    public static class ClassController implements InheritedRoute {
        @Override
        public String inherited() {
            return "inherited";
        }

        @MetaGet
        @Audience("meta")
        public String meta() {
            return "meta";
        }

        @GetMapping("/class")
        public String route() {
            return "class";
        }

        @GetMapping("/method")
        @Audience({"mobile", "web"})
        public String method() {
            return "method";
        }

        @GetMapping("/off")
        @Audience({})
        public String off() {
            return "off";
        }
    }
}
