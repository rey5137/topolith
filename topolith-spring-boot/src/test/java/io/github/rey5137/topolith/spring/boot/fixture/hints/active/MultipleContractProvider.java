package io.github.rey5137.topolith.spring.boot.fixture.hints.active;

import java.util.List;

import io.github.rey5137.topolith.spring.boot.fixture.hints.active.api.ActiveContract;
import io.github.rey5137.topolith.spring.boot.fixture.hints.active.api.SecondaryContract;

public final class MultipleContractProvider implements ActiveContract, SecondaryContract {
    @Override
    public List<Reply> exchange(List<Request> requests) {
        return requests.stream().map(request -> new Reply(request.value())).toList();
    }

    @Override
    public Inherited inherited() {
        return new Inherited("value");
    }

    @Override
    public String status() {
        return "ready";
    }
}
