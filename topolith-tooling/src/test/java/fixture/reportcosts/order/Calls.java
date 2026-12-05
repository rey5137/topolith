package fixture.reportcosts.order;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import fixture.reportcosts.payment.api.PaymentContract;

public final class Calls {
    public void overloaded(PaymentContract api) { api.accept(1); }
    public void plain(PaymentContract api) { api.accept("one"); api.accept("two"); }
    public Consumer<String> reference(PaymentContract api) { return api::accept; }
    public void txSpring(PaymentContract api) { api.accept("value"); api.accept("again"); }
    public void txJakarta(PaymentContract api) { api.accept("value"); }
    public Runnable txLambda(PaymentContract api) { return () -> api.accept("value"); }
    public void forLoop(PaymentContract api, int count) {
        for (int i = 0; i < count; i++) { api.accept("one"); api.accept("two"); }
    }
    public void whileLoop(PaymentContract api, int count) {
        while (count-- > 0) api.accept("value");
    }
    public void lambdaInLoop(PaymentContract api, int count) {
        for (int i = 0; i < count; i++) defer(() -> api.accept("value"));
    }
    public void nestedLambda(PaymentContract api, int count) {
        for (int i = 0; i < count; i++) defer(() -> defer(() -> api.accept("value")));
    }
    public void referenceInLoop(PaymentContract api, int count) {
        for (int i = 0; i < count; i++) higherOrder(api::accept);
    }
    public void iterableLambda(PaymentContract api, Iterable<String> values) {
        values.forEach(value -> api.accept(value));
    }
    public void iterableReference(PaymentContract api, Iterable<String> values) { values.forEach(api::accept); }
    public void concrete(PaymentContract api, ArrayList<String> values) { values.forEach(api::accept); }
    public void inherited(PaymentContract api, Values values) { values.forEach(api::accept); }
    public void overridden(PaymentContract api, OverrideValues values) { values.forEach(api::accept); }
    public void mapLambda(PaymentContract api, Map<String, String> values) {
        values.forEach((key, value) -> api.acceptPair(key, value));
    }
    public void mapReference(PaymentContract api, Map<String, String> values) { values.forEach(api::acceptPair); }
    public void iteratorLambda(PaymentContract api, Iterator<String> values) {
        values.forEachRemaining(value -> api.accept(value));
    }
    public void iteratorReference(PaymentContract api, Iterator<String> values) {
        values.forEachRemaining(api::accept);
    }
    public void streamLambda(PaymentContract api, List<String> values) {
        values.stream().map(value -> { api.accept(value); return value; }).toList();
    }
    public void streamReference(PaymentContract api, List<String> values) { values.stream().forEach(api::accept); }
    public void nestedIteration(PaymentContract api, List<String> values) {
        values.forEach(value -> defer(() -> api.accept(value)));
    }
    public void higherOrderLambda(PaymentContract api) { higherOrder(value -> api.accept(value)); }
    public void higherOrderReference(PaymentContract api) { higherOrder(api::accept); }
    public void storedCallback(PaymentContract api, List<String> values) {
        Consumer<String> callback = api::accept;
        values.forEach(callback);
    }
    public void lookalike(PaymentContract api, Lookalike values) { values.forEach(api::accept); }
    private static void defer(Runnable task) { task.run(); }
    private static void higherOrder(Consumer<String> consumer) { consumer.accept("value"); }
    public static class Values implements Iterable<String> {
        public Iterator<String> iterator() { return List.<String>of().iterator(); }
    }
    public static final class OverrideValues extends Values {
        @Override public void forEach(Consumer<? super String> action) { super.forEach(action); }
    }
    public static final class Lookalike {
        public void forEach(Consumer<String> action) { action.accept("value"); }
    }
}
