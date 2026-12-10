package fixture.ownershipattribution.ledger;

import fixture.ownershipattribution.host.CommitWork;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class PlainLedgerEndpoint {
    private final CommitWork.OrderTransaction orders;

    public PlainLedgerEndpoint(CommitWork.OrderTransaction orders) {
        this.orders = orders;
    }

    @PostMapping("/plain")
    public int write() {
        orders.store(9);
        return 1;
    }
}
