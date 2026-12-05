package fixture.reportcosts;

import fixture.reportcosts.order.api.OrderContract;

public final class Host {
    public void inbound(OrderContract api) { api.accept("one"); api.accept("two"); }
    public void txInbound(OrderContract api) { api.accept("value"); }
}
