package fixture.ownershipattribution.ledger;

import fixture.ownershipattribution.host.CommitHandler;
import fixture.ownershipattribution.host.CommitWork;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class LedgerHandler extends CommitHandler {
    public LedgerHandler(CommitWork.LedgerTransaction ledger, CommitWork.OrderTransaction orders,
                         CommitWork work, ObservationRegistry registry) {
        super(ledger, orders, work, registry);
    }
}
