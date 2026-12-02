package io.github.rey5137.topolith.spring.boot.eventfixture.publisher.api;

import io.github.rey5137.topolith.annotation.TopolithEvent;

@TopolithEvent
public record Created(String name) { }
