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

    /** An external payment publisher and a user listener: a listener-only host when user is internal (D-203). */
    public static ApplicationContextRunner listener(String mode) {
        String type = "fixture.payment.api.OrderPlaced";
        var payment = ModuleDescriptor.builder("payment").packageName("fixture.payment")
                .apiPackages(List.of("fixture.payment.api")).apiVersion("1.0.0").publishes(Set.of(type)).build();
        var user = ModuleDescriptor.builder("user").packageName("fixture.user").apiPackages(List.of("fixture.user.api"))
                .apiVersion("1.0.0").listens(Set.of(type)).build();
        var topology = Topology.resolve(List.of(payment, user), List.of(),
                Map.of("payment", "external", "user", mode), null);
        var events = new EventTopology(topology, Map.of(type, "payment"), Map.of("user", Set.of(type)));
        return new ApplicationContextRunner().withPropertyValues("spring.application.name=listener-host")
                .withBean(tools.jackson.databind.json.JsonMapper.class, tools.jackson.databind.json.JsonMapper::new)
                .withInitializer(context -> ((GenericApplicationContext) context).registerBean(
                        "topolithEventTransportRuntime", EventTransportRuntime.class,
                        () -> new EventTransportRuntime(context.getBeanFactory(), context.getEnvironment(), events)));
    }
}
