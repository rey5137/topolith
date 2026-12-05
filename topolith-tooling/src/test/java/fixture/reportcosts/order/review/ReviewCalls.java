package fixture.reportcosts.order.review;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import fixture.reportcosts.payment.api.PaymentContract;

public final class ReviewCalls {
    public void collect(PaymentContract api, List<String> values, boolean flag,
                        BiConsumer<ArrayList<String>, ArrayList<String>> c1,
                        BiConsumer<ArrayList<String>, ArrayList<String>> c2) {
        values.stream().collect(ArrayList<String>::new, (r, v) -> api.accept(v), flag ? c1 : c2);
    }
    public void conditionalCallback(PaymentContract api, List<String> values, boolean flag) {
        values.forEach(flag ? api::accept : value -> api.accept(value));
    }
    public void switchCallback(PaymentContract api, List<String> values, int choice) {
        values.forEach(switch (choice) {
            case 0 -> api::accept;
            case 100 -> value -> api.accept(value);
            default -> api::accept;
        });
    }
    public void tableCallback(PaymentContract api, List<String> values, int choice) {
        values.forEach(switch (choice) {
            case 0 -> api::accept;
            case 1 -> value -> api.accept(value);
            case 2 -> api::accept;
            default -> value -> api.accept(value);
        });
    }
    public void stored(PaymentContract api, List<String> values, boolean flag) {
        java.util.function.Consumer<String> callback = flag ? api::accept : value -> api.accept(value);
        values.forEach(callback);
    }
    public void staticHelper(List<String> values) {
        for (String value : values) PaymentContract.normalize(value);
        values.forEach(PaymentContract::normalize);
    }
    public static class SpringBase { }
    public static class JakartaBase { }
    public static class SpringChild extends SpringBase {
        public void call(PaymentContract api) { api.accept("value"); }
    }
    public static class JakartaChild extends JakartaBase {
        public void call(PaymentContract api) { api.accept("value"); }
    }
    public interface SpringTypeInterface { void call(PaymentContract api); }
    public interface JakartaTypeInterface { void call(PaymentContract api); }
    public interface SpringMethodInterface { void call(PaymentContract api); }
    public interface JakartaMethodInterface { void call(PaymentContract api); }
    public static class SpringTypeCaller implements SpringTypeInterface {
        public void call(PaymentContract api) { api.accept("value"); }
    }
    public static class JakartaTypeCaller implements JakartaTypeInterface {
        public void call(PaymentContract api) { api.accept("value"); }
    }
    public static class SpringMethodCaller implements SpringMethodInterface {
        public void call(PaymentContract api) { api.accept("value"); }
    }
    public static class JakartaMethodCaller implements JakartaMethodInterface {
        public void call(PaymentContract api) { api.accept("value"); }
    }
    public static class SpringMethodParent {
        public void call(PaymentContract api) { api.accept("value"); }
    }
    public static class JakartaMethodParent {
        public void call(PaymentContract api) { api.accept("value"); }
    }
    public static class SpringParentChild extends SpringMethodParent {
        @Override public void call(PaymentContract api) { api.accept("value"); }
    }
    public static class JakartaParentChild extends JakartaMethodParent {
        @Override public void call(PaymentContract api) { api.accept("value"); }
    }
    public static class SpringMethodChild extends SpringMethodCaller {
        @Override public void call(PaymentContract api) { api.accept("value"); }
    }
    public static class JakartaMethodChild extends JakartaMethodCaller {
        @Override public void call(PaymentContract api) { api.accept("value"); }
    }
}
