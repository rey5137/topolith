package io.github.rey5137.topolith.spring.boot.fixture.hints.active;

import java.io.Serializable;
import java.util.List;

import io.github.rey5137.topolith.spring.boot.fixture.hints.active.api.ActiveContract;

public final class SerializableProvider implements ActiveContract, Serializable {
    @Override
    public List<Reply> exchange(List<Request> requests) {
        return requests.stream().map(request -> new Reply(request.value())).toList();
    }

    @Override
    public Inherited inherited() {
        return new Inherited("value");
    }
}
