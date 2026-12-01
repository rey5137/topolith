package io.github.rey5137.topolith.spring.boot.fixture.aot;

import io.github.rey5137.topolith.contract.Audience;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@Configuration(proxyBeanMethods = false)
public class AotModuleConfiguration {
    @Bean
    String aotModuleBean() {
        return "active";
    }

    @RestController
    @Audience("mobile")
    public static class MobileController {
        @GetMapping("/mobile-view")
        public String view() {
            return "mobile";
        }
    }

    @RestController
    @Audience("partner")
    public static class PartnerController {
        @GetMapping("/partner-view")
        public String view() {
            return "partner";
        }
    }
}
