package fixture.dataownership.orders;

import java.sql.SQLException;
import java.sql.Statement;
import javax.sql.DataSource;

import org.springframework.jdbc.core.JdbcTemplate;

public final class OrderQueries {
    private OrderQueries() { }

    public static long[] largeBatch(Statement statement, String... sql) throws SQLException {
        for (String entry : sql) statement.addBatch(entry);
        return statement.executeLargeBatch();
    }

    public static void execute(Statement statement, String sql) throws SQLException {
        statement.execute(sql);
    }

    public static void execute(DataSource source, String sql) {
        new JdbcTemplate(source).execute(sql);
    }
}
