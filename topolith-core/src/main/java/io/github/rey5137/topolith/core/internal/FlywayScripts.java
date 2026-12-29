package io.github.rey5137.topolith.core.internal;

import java.util.regex.Pattern;

import io.github.rey5137.topolith.core.Incubating;

/** SQL candidates for module discovery and adoption. Keep undo scripts even with Flyway's community parser. */
@Incubating
public final class FlywayScripts {
    private static final Pattern SCRIPT = Pattern.compile(
            "([VU]-?\\d.*__.*|V-?\\d+(?:[._]\\d+)*|R(?:__.*)?)\\.sql");

    private FlywayScripts() {
    }

    public static boolean matches(String name) {
        return SCRIPT.matcher(name).matches();
    }
}
