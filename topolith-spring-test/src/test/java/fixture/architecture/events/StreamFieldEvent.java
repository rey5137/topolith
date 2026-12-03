package fixture.architecture.events;

public final class StreamFieldEvent extends StreamFieldBase {
    private static final java.util.stream.Stream<String> SHARED = java.util.stream.Stream.empty();
    private final String id;

    public StreamFieldEvent(String id) {
        this.id = id;
    }

    public String id() {
        return id;
    }
}
