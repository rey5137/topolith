package fixture.reportcosts.payment.api;

public interface PaymentContract {
    static String normalize(String value) { return value; }
    void accept(String value);
    default void accept(int value) { }
    void acceptPair(String key, String value);
}
