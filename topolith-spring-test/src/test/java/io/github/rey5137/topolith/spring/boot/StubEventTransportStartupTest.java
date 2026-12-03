package io.github.rey5137.topolith.spring.boot;

import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.Topology;
import io.github.rey5137.topolith.spring.test.StubEventTransport;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

/** D-201, D-203: the stub starts mocked-publisher and publisher hosts with no registry, unlike a custom transport. */
class StubEventTransportStartupTest {
    private static final String EVENT = "fixture.payment.api.Charged";

    static class Manager extends AbstractPlatformTransactionManager {
        @Override protected Object doGetTransaction() { return new Object(); }
        @Override protected void doBegin(Object tx, TransactionDefinition definition) { }
        @Override protected void doCommit(DefaultTransactionStatus status) { }
        @Override protected void doRollback(DefaultTransactionStatus status) { }
    }

    @ParameterizedTest
    @CsvSource({"external,internal,1", "internal,external,0", "internal,loopback,1"})
    void ac_evt_26_stub_satisfies_durability_without_a_registry(String publisher, String listener, int subscribed) {
        var from = ModuleDescriptor.builder("payment").packageName("fixture.payment")
                .apiPackages(List.of("fixture.payment.api")).publishes(Set.of(EVENT)).apiVersion("1.0.0").build();
        var to = ModuleDescriptor.builder("user").packageName("fixture.user").apiPackages(List.of("fixture.user.api"))
                .listens(Set.of(EVENT)).apiVersion("1.0.0").build();
        var topology = Topology.resolve(List.of(from, to), List.of(), Map.of("payment", publisher, "user", listener),
                null);
        var events = new EventTopology(topology, Map.of(EVENT, "payment"), Map.of("user", Set.of(EVENT)));
        var stub = new StubEventTransport();
        new ApplicationContextRunner().withPropertyValues("spring.application.name=stub-host")
                .withBean(JsonMapper.class, JsonMapper::new)
                .withBean(PlatformTransactionManager.class, Manager::new)
                .withBean(EventTransport.class, () -> stub)
                .withInitializer(context -> ((GenericApplicationContext) context).registerBean(
                        EventTransportRuntime.class, () -> new EventTransportRuntime(context.getBeanFactory(),
                                context.getEnvironment(), events)))
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    assertSame(stub, context.getBean(EventTransportRuntime.class).transport());
                    assertEquals(subscribed, stub.subscriptions().size());
                });
    }
}
