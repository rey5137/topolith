package io.github.rey5137.topolith.samples.inventory;

import java.util.List;

import io.github.rey5137.topolith.samples.inventory.api.CreateItem;
import io.github.rey5137.topolith.samples.inventory.api.Item;
import io.github.rey5137.topolith.samples.inventory.api.InventoryApi;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class ItemController implements InventoryApi {
    private final ItemRepository items;
    private final int defaultQuantity;
    private final int maximumQuantity;

    ItemController(ItemRepository items, @Value("${inventory.default-quantity}") int defaultQuantity,
            @Value("${inventory.maximum-quantity}") int maximumQuantity) {
        this.items = items;
        this.defaultQuantity = defaultQuantity;
        this.maximumQuantity = maximumQuantity;
    }

    @Override
    public List<Item> list() {
        return items.findAll();
    }

    @Override
    public Item get(String id) {
        return items.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @Override
    @ResponseStatus(HttpStatus.CREATED)
    public Item create(CreateItem request) {
        int quantity = request.quantity() == null ? defaultQuantity : request.quantity();
        if (request.name() == null || request.name().isBlank() || request.name().length() > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Name must contain 1 to 100 characters");
        }
        if (quantity < 0 || quantity > maximumQuantity) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Quantity is outside the allowed range");
        }
        return items.insert(request.name(), quantity);
    }
}
