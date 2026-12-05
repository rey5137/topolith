package fixture.reportblockers.order;

import java.io.InputStream;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Stream;

import fixture.reportblockers.order.api.OrderApi;
import fixture.reportblockers.payment.PaymentModule;
import fixture.reportblockers.payment.api.PaymentApi;

public final class OrderModule {
    public static final class Internal { }
    public static final class Outbound {
        public PaymentModule.Internal value;
        public InputStream unprovided(PaymentApi.Unprovided api) { return api.unprovided(); }
        public Stream<String> call(PaymentApi.Called contract) { return contract.call(); }
        public Supplier<InputStream> reference(PaymentApi.Referenced contract) { return contract::referenced; }
    }
    public static final class SharedEntity { }
    public static final class NamedEntity { }
    public static final class DefaultEntity { }
    public static final class ValueEntity { }
    public static final class OwnEntity { }
    public static final class CaseEntity { }
    public static final class PrivateEntity { }

    public static class EventBase {
        public InputStream inherited;
        public static InputStream ignored;
    }
    public static class GenericEventBase<T> { public List<T> values; }
    public @interface ControllerAlias { }
    public @interface InvisibleExchange { }

    public static final class Controller implements OrderApi.Provided, OrderApi.Frozen, OrderApi.MissingExchange,
            OrderApi.Good, OrderApi.Generic {
        public InputStream load() { return InputStream.nullInputStream(); }
        public void accept(InputStream[] values) { }
        public <T extends InputStream> String unusedBound() { return "value"; }
        public List<ValueEntity> entity() { return List.of(); }
        public String missing() { return "value"; }
        public String good() { return "value"; }
    }
    public static final class Service implements OrderApi.NonHandler {
        public String unserved() { return "value"; }
    }
}
