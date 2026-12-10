package fixture.ownershipclaims.orders;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

public final class OrderEntities {
    private OrderEntities() { }

    @Entity
    @Table(name = "orders")
    public static class Order {
        @Id private long id;
    }

    @Entity(name = "ignored_entity_name")
    @Table(catalog = "inventory", schema = "public", name = "\"Orders\"")
    public static class ImportedOrder {
        @Id private long id;
    }

    @Entity(name = "named_order")
    public static class NamedOrder {
        @Id private long id;
    }

    @Entity
    public static class Draft {
        @Id private long id;
    }
}
