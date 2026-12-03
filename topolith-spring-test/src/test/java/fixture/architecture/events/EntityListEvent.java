package fixture.architecture.events;

import fixture.architecture.contracts.EntityOrder;

public record EntityListEvent(java.util.List<EntityOrder> orders) {
}
