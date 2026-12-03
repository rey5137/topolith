package fixture.architecture.events;

public record ValueEvent(String id, java.util.List<String> tags, java.time.Instant at) {
    static final java.util.stream.Stream<String> UNUSED = null;
}
