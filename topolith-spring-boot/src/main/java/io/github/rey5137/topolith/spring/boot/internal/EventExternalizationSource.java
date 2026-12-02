package io.github.rey5137.topolith.spring.boot.internal;

import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.spring.boot.EventTransport;

/** Internal seam for optional persistent event adapters. */
@Incubating
public interface EventExternalizationSource {
    java.util.Set<String> publishingModules();
    java.util.Set<String> listeningModules();
    boolean enabled();
    boolean publishes(String module, String eventType);
    EventTransport transport();
    String destination(String eventType);
}
