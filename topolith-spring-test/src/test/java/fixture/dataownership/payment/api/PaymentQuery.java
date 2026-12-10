package fixture.dataownership.payment.api;

import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

@HttpExchange("/payment")
public interface PaymentQuery {
    @GetExchange("/jdbc") int jdbc();
    @GetExchange("/native") int nativeQuery();
}
