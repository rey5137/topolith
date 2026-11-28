package io.github.rey5137.topolith.spring.boot.audiencefixture.foreign.api;

import io.github.rey5137.topolith.contract.ModuleUnavailableException;
import io.github.rey5137.topolith.spring.boot.ContextCarrier;
import io.github.rey5137.topolith.spring.boot.TenantContext;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.MDC;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("never-scanned")
public class ForeignController {
    private final TenantContext tenant;
    private final ContextCarrier carrier;
    private final HttpServletRequest request;

    public ForeignController(TenantContext tenant, ContextCarrier carrier, HttpServletRequest request) {
        this.tenant = tenant;
        this.carrier = carrier;
        this.request = request;
    }

    @GetMapping("/foreign")
    public String route() {
        if ("fail".equals(request.getHeader("X-Action"))) {
            throw new ModuleUnavailableException("downstream", "secret");
        }
        return tenant.current() + "|" + MDC.get("user.id") + "|" + carrier.current();
    }
}
