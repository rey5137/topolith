package example;

import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

@SpringJUnitConfig(SpringRecordingTest.Config.class)
class SpringRecordingTest {
    @Test
    void propertiesReachTheSpringFork() throws Exception { PlainTest.check("spring"); }

    @Configuration(proxyBeanMethods = false)
    static class Config {
        @Bean ObservationRegistry registry() { return ObservationRegistry.create(); }
    }
}
