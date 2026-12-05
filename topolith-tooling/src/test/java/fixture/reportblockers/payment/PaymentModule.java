package fixture.reportblockers.payment;

import fixture.reportblockers.order.OrderModule;

public final class PaymentModule {
    public static final class Internal { }
    public static final class Inbound { public OrderModule.Internal value; }
    public static final class SharedEntity { }
    public static final class NamedEntity { }
    public static final class DefaultEntity { }
    public static final class CaseEntity { }
}
