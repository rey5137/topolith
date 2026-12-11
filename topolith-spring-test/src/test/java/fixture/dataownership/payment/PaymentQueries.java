package fixture.dataownership.payment;

import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;

import fixture.dataownership.payment.api.PaymentQuery;
import io.github.rey5137.topolith.core.TopolithException;
import jakarta.persistence.EntityManagerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class PaymentQueries implements PaymentQuery {
    public static final String SQL = "select count(*) from public.orders";
    public static final String UNICODE_SQL = "select count(*) from café";
    private final JdbcTemplate jdbc;
    private final EntityManagerFactory entityManagers;
    private final AtomicReference<TopolithException> rejected = new AtomicReference<>();

    public PaymentQueries(DataSource source, EntityManagerFactory entityManagers) {
        this.jdbc = new JdbcTemplate(source);
        this.entityManagers = entityManagers;
    }

    @Override public int jdbc() {
        try {
            return jdbc.queryForObject(SQL, Integer.class);
        } catch (TopolithException failure) {
            rejected.set(failure);
            throw failure;
        }
    }

    @Override public int nativeQuery() {
        try (var manager = entityManagers.createEntityManager()) {
            return ((Number) manager.createNativeQuery(SQL, Long.class).getSingleResult()).intValue();
        } catch (TopolithException failure) {
            rejected.set(failure);
            throw failure;
        }
    }

    @Override public int unicode(boolean own) {
        try {
            return jdbc.queryForObject(own ? "select count(*) from crème" : UNICODE_SQL, Integer.class);
        } catch (TopolithException failure) {
            rejected.set(failure);
            throw failure;
        }
    }

    public TopolithException rejected() { return rejected.getAndSet(null); }

    public static int count(DataSource source, String table) {
        return new JdbcTemplate(source).queryForObject("select count(*) from " + table, Integer.class);
    }
}
