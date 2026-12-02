package io.github.rey5137.topolith.spring.boot;

import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.Topology;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.support.GenericApplicationContext;

public final class EventRegistryHost {
    private EventRegistryHost() { }

    public static ApplicationContextRunner publisher(String mode) {
        var payment = ModuleDescriptor.builder("payment").packageName("fixture.payment")
                .apiPackages(List.of("fixture.payment.api")).apiVersion("1.0.0")
                .publishes(Set.of("fixture.payment.api.OrderPlaced")).build();
        var topology = Topology.resolve(List.of(payment), List.of(), Map.of("payment", mode), null);
        var events = new EventTopology(topology, Map.of("fixture.payment.api.OrderPlaced", "payment"), Map.of());
        return new ApplicationContextRunner().withInitializer(context -> {
            var generic = (GenericApplicationContext) context;
            generic.registerBean("topolithEventTransportRuntime", EventTransportRuntime.class,
                    () -> new EventTransportRuntime(context.getBeanFactory(), context.getEnvironment(), events));
        });
    }
}
