package io.github.rey5137.topolith.samples.hosts.gateway;

import io.github.rey5137.topolith.contract.ModuleUnavailableException;
import io.github.rey5137.topolith.samples.user.UserAudienceController;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class GatewayFailureSampleTest {
    @Test
    void ac_aud_25_sample_handles_unavailability_as_plain_http() throws Exception {
        MockMvcBuilders.standaloneSetup(new UnavailableController()).build()
                .perform(get("/token").header("Authorization", "Bearer sample-client-token"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().string(""));
    }

    @RestController
    static class UnavailableController extends UserAudienceController {
        @Override
        @GetMapping("/token")
        public String token(String authorization) {
            throw new ModuleUnavailableException("user", "unavailable");
        }
    }
}
