package fixture.reportblockers.payment.api;

import java.io.InputStream;
import java.util.List;
import java.util.stream.Stream;

public final class PaymentApi {
    public interface Called { Stream<String> call(); }
    public interface Unprovided { InputStream unprovided(); }
    public interface Required { InputStream required(); }
    public interface Referenced { InputStream referenced(); }
    public record ListenedEvent(List<InputStream> streams) { }
    public record UnpublishedEvent(InputStream stream) { }
}
