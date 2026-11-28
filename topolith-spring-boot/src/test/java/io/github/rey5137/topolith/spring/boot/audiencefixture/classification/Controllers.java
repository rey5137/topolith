package io.github.rey5137.topolith.spring.boot.audiencefixture.classification;

import io.github.rey5137.topolith.contract.Audience;
import io.github.rey5137.topolith.contract.ModuleUnavailableException;
import io.github.rey5137.topolith.spring.boot.ContextCarrier;
import io.github.rey5137.topolith.spring.boot.TenantContext;
import io.github.rey5137.topolith.spring.boot.audiencefixture.classification.api.Routes;
import io.github.rey5137.topolith.spring.boot.audiencefixture.other.api.OtherRoutes;
import java.util.concurrent.Callable;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;

public final class Controllers {
    private Controllers() {
    }

    public interface AudienceRoute extends Routes {
        @Override
        @Audience("mobile")
        String contract();
    }

    @RestController
    @Profile("interface")
    public static class InterfaceAudience implements AudienceRoute {
        @Override
        @GetMapping("/contract")
        public String contract() { return "contract"; }
    }

    @RestController
    @Profile("direct")
    public static class Direct implements Routes {
        @Override
        @Audience("mobile")
        @GetMapping("/contract")
        public String contract() { return "contract"; }
    }

    @RestController
    @Profile("inherited")
    @Audience("mobile")
    public static class Inherited implements Routes {
        @Override
        @GetMapping("/contract")
        public String contract() { return "contract"; }
    }

    @RestController
    @Profile({"mixed", "advice", "unhandled"})
    @Audience("mobile")
    public static class Mixed implements Routes {
        @Override
        @Audience({})
        @GetMapping("/contract")
        public String contract() { return "contract"; }

        @GetMapping("/audience")
        public String audience() { return "audience"; }

        @Audience({})
        @GetMapping("/plain")
        public String plain() { return "plain"; }
    }

    @RestController
    @Profile("wire")
    @Audience("mobile")
    public static class Wire implements Routes {
        private final ObjectProvider<TenantContext> tenants;
        private final ContextCarrier carrier;
        private final HttpServletRequest request;
        private final ObjectProvider<OtherRoutes> routes;

        public Wire(ObjectProvider<TenantContext> tenants, ContextCarrier carrier, HttpServletRequest request,
                ObjectProvider<OtherRoutes> routes) {
            this.tenants = tenants;
            this.carrier = carrier;
            this.request = request;
            this.routes = routes;
        }

        @Override
        @Audience({})
        @GetMapping("/wire/contract")
        public String contract() { return probe(); }

        @GetMapping("/wire/audience")
        public String audience() {
            return "call".equals(request.getHeader("X-Action")) ? routes.getObject().call() : probe();
        }

        @GetMapping("/wire/async")
        public Callable<String> async() { return this::probe; }

        @Audience({})
        @GetMapping("/wire/plain")
        public String plain() { return probe(); }

        private String probe() {
            if ("fail".equals(request.getHeader("X-Action"))) {
                throw new ModuleUnavailableException("downstream", "secret");
            }
            TenantContext tenant = tenants.getIfAvailable();
            return (tenant == null ? null : tenant.current()) + "|" + MDC.get("user.id") + "|" + carrier.current();
        }

        @ExceptionHandler(ModuleUnavailableException.class)
        @ResponseStatus(HttpStatus.I_AM_A_TEAPOT)
        public String unavailable() { return "host error"; }
    }

    @RestController
    @Profile("audienceonly")
    public static class AudienceOnly {
        @Audience("mobile")
        @GetMapping("/audience-only")
        public String contract() { return "audience"; }

        @ExceptionHandler(ModuleUnavailableException.class)
        public String handle() { return "unavailable"; }
    }

    @RestController
    @Profile("contractonly")
    public static class ContractOnly implements Routes {
        @Override
        @GetMapping("/contract")
        public String contract() { return "contract"; }

        @ExceptionHandler(ModuleUnavailableException.class)
        public String handle() { return "unavailable"; }
    }

    @RestController
    @Profile("local")
    public static class Local implements Routes {
        @Override
        @GetMapping("/contract")
        public String contract() { return "contract"; }

        @Audience("mobile")
        @GetMapping("/audience")
        public String audience() { return "audience"; }

        @ExceptionHandler(ModuleUnavailableException.class)
        public String handle() { return "unavailable"; }
    }

    @RestControllerAdvice(assignableTypes = Mixed.class)
    @Profile("advice")
    public static class Advice {
        @ExceptionHandler(ModuleUnavailableException.class)
        public String handle() { return "unavailable"; }
    }

    @RestControllerAdvice(assignableTypes = Local.class)
    @Profile("unhandled")
    public static class InapplicableAdvice {
        @ExceptionHandler(ModuleUnavailableException.class)
        public String handle() { return "unavailable"; }
    }
}
