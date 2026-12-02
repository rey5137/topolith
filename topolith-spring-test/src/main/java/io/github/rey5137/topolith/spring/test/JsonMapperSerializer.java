package io.github.rey5137.topolith.spring.test;

import java.lang.reflect.Type;

import tools.jackson.databind.json.JsonMapper;

/** Uses the host's event payload mapper, including its modules and visibility settings (D-189). */
final class JsonMapperSerializer implements ByValueSerializer {
    private final JsonMapper mapper;

    JsonMapperSerializer(JsonMapper mapper) { this.mapper = mapper; }

    @Override
    public Copy copy(Object value, Type type) {
        byte[] json = json(value, type);
        return new Copy(mapper.readValue(json, mapper.getTypeFactory().constructType(type)),
                mapper.readValue(json, Object.class));
    }

    @Override
    public Object tree(Object value, Type type) { return mapper.readValue(json(value, type), Object.class); }

    private byte[] json(Object value, Type type) {
        return mapper.writerFor(mapper.getTypeFactory().constructType(type)).writeValueAsBytes(value);
    }
}
