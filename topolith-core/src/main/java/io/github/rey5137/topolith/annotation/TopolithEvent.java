package io.github.rey5137.topolith.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import io.github.rey5137.topolith.core.Incubating;

/** Declares an event type in a module's api packages (R-EVT-01). */
@Incubating
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface TopolithEvent {
}
