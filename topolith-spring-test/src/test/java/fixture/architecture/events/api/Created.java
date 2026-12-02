package fixture.architecture.events.api;

import io.github.rey5137.topolith.annotation.TopolithEvent;

@TopolithEvent
public record Created(String name) { }
