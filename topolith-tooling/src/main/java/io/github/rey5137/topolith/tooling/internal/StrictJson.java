package io.github.rey5137.topolith.tooling.internal;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.github.rey5137.topolith.core.internal.RecordingFiles;

/** Minimal strict JSON reader for recorded evidence. */
final class StrictJson {
    private StrictJson() { }

    static Node parse(String input) {
        return node(RecordingFiles.parse(input));
    }

    private static Node node(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Node> object = new LinkedHashMap<>();
            map.forEach((key, item) -> object.put((String) key, node(item)));
            return new Node(object);
        }
        if (value instanceof List<?> list) {
            List<Node> array = new ArrayList<>();
            for (Object item : list) { array.add(node(item)); }
            return new Node(array);
        }
        return new Node(value instanceof Long number ? BigInteger.valueOf(number) : value);
    }

    static final class Node implements Iterable<Node> {
        private final Object value;
        Node(Object value) { this.value = value; }
        boolean isNull() { return value == null; }
        boolean isObject() { return value instanceof Map<?, ?>; }
        boolean isArray() { return value instanceof List<?>; }
        boolean isTextual() { return value instanceof String; }
        String asText() { return (String) value; }
        boolean isIntegralNumber() { return value instanceof BigInteger; }
        boolean canConvertToLong() { return ((BigInteger) value).bitLength() <= 63; }
        long asLong() { return ((BigInteger) value).longValue(); }
        Node get(String name) { return isObject() ? (Node) ((Map<?, ?>) value).get(name) : null; }
        @Override public Iterator<Node> iterator() {
            if (!(value instanceof List<?> list)) throw new IllegalArgumentException();
            return list.stream().map(Node.class::cast).iterator();
        }
    }
}
