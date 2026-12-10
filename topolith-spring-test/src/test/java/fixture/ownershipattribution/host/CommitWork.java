package fixture.ownershipattribution.host;

import fixture.ownershipattribution.ledger.LedgerCommand;
import fixture.ownershipattribution.orders.OrderCommit;
import io.micrometer.observation.ObservationRegistry;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import javax.sql.DataSource;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.ClassUtils;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

public class CommitWork {
    public interface LedgerTransaction {
        void store(long id, boolean crossOwner);
        void readThroughOrders();
        void readLedgerThroughOrders();
    }

    public interface OrderTransaction {
        void store(long id);
    }

    public record AtCommit(String observation, String transaction, String contextPath, String servletPath,
                           boolean ledgerFrame, boolean staged) { }

    private final EntityManager manager;
    private final DataSource source;
    private final ObservationRegistry registry;
    private volatile AtCommit atCommit;
    private volatile RuntimeException failure;

    public CommitWork(EntityManagerFactory factory, DataSource source, ObservationRegistry registry) {
        this.manager = SharedEntityManagerCreator.createSharedEntityManager(factory);
        this.source = source;
        this.registry = registry;
    }

    public void write(long id, boolean crossOwner, boolean stageFirst) {
        if (stageFirst) {
            manager.persist(new LedgerCommand.Entry(id));
            manager.flush();
        }
        if (crossOwner) manager.persist(new OrderCommit.PendingOrder(id));
        else manager.persist(new LedgerCommand.Entry(id));
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void beforeCommit(boolean readOnly) {
                var observation = registry.getCurrentObservation();
                var attributes = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
                var request = attributes == null ? null : attributes.getRequest();
                boolean ledgerFrame = StackWalker.getInstance().walk(frames -> frames.anyMatch(frame ->
                        frame.getClassName().startsWith("fixture.ownershipattribution.ledger.")
                                && !ClassUtils.isCglibProxyClassName(frame.getClassName())));
                atCommit = new AtCommit(observation == null ? null : observation.getContext().getName(),
                        TransactionSynchronizationManager.getCurrentTransactionName(),
                        request == null ? null : request.getContextPath(),
                        request == null ? null : request.getServletPath(), ledgerFrame, stageFirst);
            }
        });
    }

    public int invoke(Runnable call) {
        try {
            call.run();
            return 1;
        } catch (RuntimeException rejected) {
            failure = rejected;
            throw rejected;
        }
    }

    public DataSource source() { return source; }
    public AtCommit atCommit() { return atCommit; }
    public RuntimeException failure() { return failure; }
}
