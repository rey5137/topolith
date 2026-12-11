package io.github.rey5137.topolith.core.internal;

import java.util.function.BooleanSupplier;

import io.github.rey5137.topolith.core.Incubating;

/** Baseline ownership applies to the exact class-path root of the resource (D-63). */
@Incubating
public final class BaselineRoots {
    private BaselineRoots() {
    }

    public static boolean accepts(boolean holdsModuleDescriptor, boolean directory, BooleanSupplier hasDescriptors) {
        return holdsModuleDescriptor || directory && !hasDescriptors.getAsBoolean();
    }
}
