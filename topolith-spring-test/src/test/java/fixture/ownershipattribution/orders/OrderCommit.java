package fixture.ownershipattribution.orders;

import fixture.ownershipattribution.host.CommitWork;
import fixture.ownershipattribution.ledger.api.LedgerWrite;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class OrderCommit implements CommitWork.OrderTransaction {
    private final CommitWork work;

    public OrderCommit(CommitWork work) {
        this.work = work;
    }

    @Override
    @Transactional
    public void store(long id) {
        work.write(id, true, false);
    }

    public static int call(LedgerWrite ledger, long id, boolean crossOwner) {
        return ledger.write(id, crossOwner);
    }

    public static void read(DataSource source, String sql) {
        new JdbcTemplate(source).execute(sql);
    }

    @Entity
    @Table(name = "orders")
    public static class PendingOrder {
        @Id private long id;

        protected PendingOrder() { }

        public PendingOrder(long id) {
            this.id = id;
        }
    }
}
