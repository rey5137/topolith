package io.github.rey5137.topolith.tooling.internal;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Minimal strict JSON reader for recorded evidence. */
final class StrictJson {
    private final String input;
    private int offset;

    private StrictJson(String input) { this.input = input; }

    static Node parse(String input) {
        StrictJson reader = new StrictJson(input);
        Node result = reader.value(0);
        reader.space();
        if (reader.offset != input.length()) throw new IllegalArgumentException();
        return result;
    }

    private Node value(int depth) {
        if (depth > 128) throw new IllegalArgumentException();
        space();
        if (offset == input.length()) throw new IllegalArgumentException();
        char c = input.charAt(offset);
        if (c == '"') return new Node(string());
        if (c == '{') {
            offset++;
            Map<String, Node> object = new LinkedHashMap<>();
            if (!take('}')) {
                do {
                    space();
                    if (offset == input.length() || input.charAt(offset) != '"') throw new IllegalArgumentException();
                    String key = string();
                    if (!take(':') || object.putIfAbsent(key, value(depth + 1)) != null) {
                        throw new IllegalArgumentException();
                    }
                } while (take(','));
                if (!take('}')) throw new IllegalArgumentException();
            }
            return new Node(object);
        }
        if (c == '[') {
            offset++;
            List<Node> array = new ArrayList<>();
            if (!take(']')) {
                do { array.add(value(depth + 1)); } while (take(','));
                if (!take(']')) throw new IllegalArgumentException();
            }
            return new Node(array);
        }
        for (String literal : List.of("true", "false", "null")) {
            if (input.startsWith(literal, offset)) {
                offset += literal.length();
                return new Node(literal.equals("null") ? null : Boolean.valueOf(literal));
            }
        }
        int start = offset;
        if (c == '-') offset++;
        if (offset == input.length() || input.charAt(offset) < '0' || input.charAt(offset) > '9') {
            throw new IllegalArgumentException();
        }
        if (input.charAt(offset++) != '0') {
            while (offset < input.length() && input.charAt(offset) >= '0' && input.charAt(offset) <= '9') offset++;
        }
        BigInteger number = new BigInteger(input.substring(start, offset));
        if (number.bitLength() > 63) throw new IllegalArgumentException();
        return new Node(number);
    }

    private String string() {
        offset++;
        StringBuilder result = new StringBuilder();
        while (offset < input.length()) {
            char c = input.charAt(offset++);
            if (c == '"') return result.toString();
            if (c < 0x20) throw new IllegalArgumentException();
            if (c != '\\') { result.append(c); continue; }
            if (offset == input.length()) throw new IllegalArgumentException();
            char escape = input.charAt(offset++);
            switch (escape) {
                case '"', '\\', '/' -> result.append(escape);
                case 'b' -> result.append('\b');
                case 'f' -> result.append('\f');
                case 'n' -> result.append('\n');
                case 'r' -> result.append('\r');
                case 't' -> result.append('\t');
                case 'u' -> {
                    if (offset + 4 > input.length()) throw new IllegalArgumentException();
                    int code = 0;
                    for (int i = 0; i < 4; i++) {
                        char hex = input.charAt(offset++);
                        int digit = hex >= '0' && hex <= '9' ? hex - '0'
                                : hex >= 'a' && hex <= 'f' ? hex - 'a' + 10
                                : hex >= 'A' && hex <= 'F' ? hex - 'A' + 10 : -1;
                        if (digit < 0) throw new IllegalArgumentException();
                        code = code * 16 + digit;
                    }
                    result.append((char) code);
                }
                default -> throw new IllegalArgumentException();
            }
        }
        throw new IllegalArgumentException();
    }

    private boolean take(char c) {
        space();
        if (offset < input.length() && input.charAt(offset) == c) { offset++; return true; }
        return false;
    }

    private void space() {
        while (offset < input.length() && " \t\r\n".indexOf(input.charAt(offset)) >= 0) offset++;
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
