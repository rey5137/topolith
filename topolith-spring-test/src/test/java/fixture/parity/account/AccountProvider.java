package fixture.parity.account;

import fixture.parity.account.api.Account;
import fixture.parity.support.RequestState;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class AccountProvider implements Account {
    @Override public String state() { return RequestState.current(); }

    @Override public String failure() { throw new IllegalArgumentException("rejected"); }
}
