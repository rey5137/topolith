package fixture.reportcosts.order;

import fixture.reportcosts.payment.api.PaymentContract;

public final class TransactionalCaller {
    public void call(PaymentContract api) { api.accept("value"); }
}
