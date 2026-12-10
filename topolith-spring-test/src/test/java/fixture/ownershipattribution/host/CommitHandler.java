package fixture.ownershipattribution.host;

import fixture.ownershipattribution.ledger.api.LedgerWrite;
import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.spring.boot.observation.ModuleCallContext;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;

public class CommitHandler implements LedgerWrite {
    private final CommitWork.LedgerTransaction ledger;
    private final CommitWork.OrderTransaction orders;
    private final CommitWork work;
    private final ObservationRegistry registry;

    protected CommitHandler(CommitWork.LedgerTransaction ledger, CommitWork.OrderTransaction orders,
                            CommitWork work, ObservationRegistry registry) {
        this.ledger = ledger;
        this.orders = orders;
        this.work = work;
        this.registry = registry;
    }

    @Override
    public int write(long id, boolean crossOwner) {
        return work.invoke(() -> ledger.store(id, crossOwner));
    }

    @Override
    public int routed(long id) {
        return work.invoke(() -> orders.store(id));
    }

    @Override
    public int observed(long id) {
        return Observation.createNotStarted("topolith.module.call",
                        () -> new ModuleCallContext("orders", Mode.INTERNAL, LedgerWrite.class, "observed"), registry)
                .observe(() -> work.invoke(() -> ledger.store(id, false)));
    }
}
