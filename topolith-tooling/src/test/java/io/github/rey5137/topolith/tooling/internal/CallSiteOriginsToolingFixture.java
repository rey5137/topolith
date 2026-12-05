package io.github.rey5137.topolith.tooling.internal;

import java.io.Serializable;

class CallSiteOriginsToolingFixture {
    void enclosing(int count) {
        for (int i = 0; i < count; i++) {
            Runnable lambda = (Runnable & Serializable) () -> {
                target();
                Runnable nested = (Runnable & Serializable) () -> nestedTarget();
                nested.run();
            };
            lambda.run();
            Runnable reference = this::target;
            reference.run();
        }
        String value = "count=" + count;
        consume(value);
    }

    private void target() { }
    private void nestedTarget() { }
    private void consume(String value) { }
}
