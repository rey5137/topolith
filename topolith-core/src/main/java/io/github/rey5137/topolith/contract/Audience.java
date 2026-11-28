package io.github.rey5137.topolith.contract;

import io.github.rey5137.topolith.core.Incubating;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Declares the audiences served by a handler method, controller, or controller package (R-AUD-01). */
@Incubating
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE, ElementType.PACKAGE})
public @interface Audience {
    /** Request attribute containing the selected audience name. */
    String REQUEST_ATTRIBUTE = "io.github.rey5137.topolith.contract.Audience.name";

    String[] value();
}
