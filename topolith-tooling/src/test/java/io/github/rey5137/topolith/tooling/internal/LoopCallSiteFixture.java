package io.github.rey5137.topolith.tooling.internal;

class LoopCallSiteFixture {
    void examples(int n, int[] array, Iterable<String> iterable) {
        straight();
        if (n > 0) {
            conditional();
        }
        try {
            risky();
        } catch (IllegalArgumentException ex) {
            caught();
        }
        switch (n) {
            case 1 -> switched();
            default -> other();
        }
        new StringBuilder();
        staticCall();
        Runnable reference = LoopCallSiteFixture::staticCall;
        for (int i = 0; i < n; i++) {
            inFor();
        }
        while (loopCondition()) {
            inWhile();
        }
        do {
            inDoWhile();
        } while (n-- > 0);
        for (int item : array) {
            inArray();
        }
        for (String item : iterable) {
            inIterable();
        }
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                inNested();
            }
        }
        for (int i = 0; i < n; i++) {
            if (i == 1) continue;
            controlled();
            if (i == 2) break;
        }
        for (int i = 0; i < n; i++) {
            Runnable lambda = () -> {
                inLambda();
                Runnable nested = () -> inNestedLambda();
                nested.run();
            };
            lambda.run();
        }
        reference.run();
    }

    private void straight() { }
    private void conditional() { }
    private void risky() { }
    private void caught() { }
    private void switched() { }
    private void other() { }
    private static void staticCall() { }
    private void inFor() { }
    private boolean loopCondition() { return false; }
    private void inWhile() { }
    private void inDoWhile() { }
    private void inArray() { }
    private void inIterable() { }
    private void inNested() { }
    private void controlled() { }
    private void inLambda() { }
    private void inNestedLambda() { }
}
