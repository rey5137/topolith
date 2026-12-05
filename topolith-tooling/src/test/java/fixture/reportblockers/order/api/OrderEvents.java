package fixture.reportblockers.order.api;

import java.io.InputStream;
import java.util.List;
import java.util.stream.Stream;

import fixture.reportblockers.order.OrderModule;

public final class OrderEvents {
    public static final class InheritedEvent extends OrderModule.EventBase { }
    public record PublishedEvent(List<Stream<String>> values) { }
    public static final class GenericInheritedEvent extends OrderModule.GenericEventBase<InputStream> { }
    public record ValueEvent(String value) { }
    public record UnpublishedEvent(InputStream ignored) { }
}
