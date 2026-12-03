package io.github.rey5137.topolith.samples.user.service;

import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.Topology;
import io.github.rey5137.topolith.samples.paymenttests.StubPaymentEvents;
import io.github.rey5137.topolith.spring.boot.EventTransport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.context.ConfigurableApplicationContext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Starts the shipped service topology with an isolated database and HTTP-only event stub. */
@SpringBootTest(classes = UserServiceApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "topolith.events.transport=mockedPaymentEvents",
                "spring.config.location=classpath:/config/user-service/",
                "spring.datasource.url=jdbc:h2:mem:user-service-test;DB_CLOSE_DELAY=-1"
        })
@Import(StubPaymentEvents.class)
class UserServiceSmokeTest {
    @Autowired
    ConfigurableApplicationContext context;

    @Test
    void d201_http_only_context_selects_stub_transport() {
        var transport = context.getBean("mockedPaymentEvents", EventTransport.class);
        assertEquals("stub", transport.broker("payment"));
        assertEquals("mockedPaymentEvents", context.getEnvironment().getProperty("topolith.events.transport"));
        assertTrue(context.isActive());
    }

    /** The executable artifact itself is required after {@code package} by the pom's {@code requireFilesExist}. */
    @Test
    void ac_build_08_user_api_and_module_descriptors_are_on_the_service_classpath() {
        ClassLoader loader = getClass().getClassLoader();
        assertNotNull(loader.getResource("META-INF/topolith/apis/user.properties"));
        assertNotNull(loader.getResource("META-INF/topolith/modules/user.properties"));
    }

    /** The executable artifact itself is required after {@code package} by the pom's {@code requireFilesExist}. */
    @Test
    void ac_build_08_standalone_service_runs_only_its_own_module_internal() {
        Topology topology = context.getBean(Topology.class);
        assertEquals(Mode.INTERNAL, topology.mode("user"));
        assertEquals(Mode.EXTERNAL, topology.mode("payment"));
    }
}
