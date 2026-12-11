package io.github.rey5137.topolith.samples.inventory.api;

import java.util.List;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

/** Lists, looks up and creates inventory items. */
@HttpExchange("/items")
public interface InventoryApi {
    @GetExchange
    List<Item> list();

    @GetExchange("/{id}")
    Item get(@PathVariable("id") String id);

    @PostExchange
    Item create(@RequestBody CreateItem request);
}
