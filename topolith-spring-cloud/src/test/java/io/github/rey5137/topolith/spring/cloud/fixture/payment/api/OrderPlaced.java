package io.github.rey5137.topolith.spring.cloud.fixture.payment.api;

import io.github.rey5137.topolith.annotation.TopolithEvent;

@TopolithEvent
public record OrderPlaced(String id) { }
