package fixture.ownershipattribution.ledger;

import fixture.ownershipattribution.host.CommitWork;
import fixture.ownershipattribution.orders.OrderCommit;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class LedgerCommand implements CommitWork.LedgerTransaction {
    private final CommitWork work;

    public LedgerCommand(CommitWork work) {
        this.work = work;
    }

    @Override
    @Transactional
    public void store(long id, boolean crossOwner) {
        work.write(id, crossOwner, crossOwner);
    }

    @Override
    @Transactional
    public void readThroughOrders() {
        OrderCommit.read(work.source(), "select id from orders");
    }

    @Override
    public void readLedgerThroughOrders() {
        OrderCommit.read(work.source(), "select id from ledger_entries");
    }

    @Entity
    @Table(name = "ledger_entries")
    public static class Entry {
        @Id private long id;

        protected Entry() { }

        public Entry(long id) {
            this.id = id;
        }
    }
}
