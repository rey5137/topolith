package fixture.reportblockers.order.api;

import java.io.InputStream;
import java.util.List;

import fixture.reportblockers.order.OrderModule;

public final class OrderApi {
    public interface Provided {
        InputStream load();
        void accept(InputStream[] values);
        <T extends InputStream> String unusedBound();
        private InputStream helper() { return InputStream.nullInputStream(); }
    }
    public interface Bounded<T extends InputStream> { List<T> bound(); }
    public interface GenericLoad<T> { List<T> inherited(); }
    public interface BoundChild extends GenericLoad<InputStream> { }
    public interface GenericParent<T> { }
    public interface Generic extends GenericParent<InputStream> { }
    public interface Frozen { List<OrderModule.ValueEntity> entity(); }
    public interface MissingExchange { String missing(); }
    public interface NonHandler { String unserved(); }
    public interface Both { String missingBoth(); }
    public interface Parent { String good(); }
    public interface Good extends Parent {
        String toString();
        boolean equals(Object other);
        int hashCode();
        default String helper() { return "value"; }
    }
    // D-224 seeds: off the descriptor's provides unless a test adds them.
    public interface Listed { String listedGet(); }
    public interface Separate { String separate(); String other(); }
    public interface Partial { String annotated(); String plain(); }
    public interface Redeclared extends Parent { String good(); }
}
