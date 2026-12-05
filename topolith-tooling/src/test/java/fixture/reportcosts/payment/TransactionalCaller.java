package fixture.reportcosts.payment;

import fixture.reportcosts.order.api.OrderContract;

public final class TransactionalCaller {
    public void call(OrderContract api) { api.accept("value"); }
}
