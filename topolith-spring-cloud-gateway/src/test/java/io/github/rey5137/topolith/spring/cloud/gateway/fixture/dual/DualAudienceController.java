package io.github.rey5137.topolith.spring.cloud.gateway.fixture.dual;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import io.github.rey5137.topolith.contract.Audience;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Audience({"mobile", "partner"})
public class DualAudienceController {
    @RequestMapping("/inspect")
    public String inspect(HttpServletRequest request) throws IOException {
        String value = request.getParameter("value");
        String body = new String(request.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return String.join("|", request.getRequestURI(), request.getHeader("X-Audience"), String.valueOf(value), body,
                String.valueOf(request.getHeader("X-Forwarded-For")));
    }
}
