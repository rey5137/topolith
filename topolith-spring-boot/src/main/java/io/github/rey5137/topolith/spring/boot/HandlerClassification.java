package io.github.rey5137.topolith.spring.boot;

import java.util.Set;

/** The module and wire behaviour of one MVC handler method. */
record HandlerClassification(Kind kind, String owner, Set<String> audiences) {
    enum Kind {
        CONTRACT, AUDIENCE, PLAIN_MODULE, HOST
    }
}
