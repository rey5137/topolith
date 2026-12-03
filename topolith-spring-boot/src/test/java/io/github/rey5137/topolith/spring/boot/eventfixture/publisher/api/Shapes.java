package io.github.rey5137.topolith.spring.boot.eventfixture.publisher.api;

/** Types a hand-written descriptor can list in `publishes`; only the last two are valid. */
public final class Shapes {
    private Shapes() { }

    public interface Contract { }
    public @interface Marker { }
    public enum Kind { ONE }
    public abstract static class Base { }
    public static class Open { }
    public final class Inner { }
    public record Valid(String name) { }
    public static final class Closed { }
}
