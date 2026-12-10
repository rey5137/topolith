package fixture.dataownership.orders;

import jakarta.annotation.PostConstruct;
import javax.sql.DataSource;

public class StartupUpdate {
    private final DataSource source;

    public StartupUpdate(DataSource source) {
        this.source = source;
    }

    @PostConstruct
    void update() {
        OrderQueries.execute(source, "insert into payments values (7)");
    }
}
