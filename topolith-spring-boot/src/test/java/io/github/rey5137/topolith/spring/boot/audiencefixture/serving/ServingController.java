package io.github.rey5137.topolith.spring.boot.audiencefixture.serving;

import io.github.rey5137.topolith.contract.Audience;
import io.github.rey5137.topolith.spring.boot.audiencefixture.serving.api.ServingContract;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ServingController implements ServingContract {
    private final HttpServletRequest request;

    public ServingController(HttpServletRequest request) { this.request = request; }

    @Override
    @GetMapping("/contract")
    public String contract() { return "contract"; }

    @Audience({"mobile", "partner"})
    @CrossOrigin(origins = "https://example.test")
    @GetMapping(path = "/shared", headers = "X-Route=yes", version = "1.0")
    public String shared() { return (String) request.getAttribute(Audience.REQUEST_ATTRIBUTE); }

    @Audience("mobile")
    @GetMapping("/fail")
    public String fail() { throw new IllegalArgumentException("failure"); }
}
