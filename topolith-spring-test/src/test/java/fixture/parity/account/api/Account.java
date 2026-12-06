package fixture.parity.account.api;

import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

@HttpExchange("/parity-account")
public interface Account {
    @GetExchange("/state")
    String state();

    @GetExchange("/failure")
    String failure();

    default String twice() {
        state();
        return state();
    }
}
