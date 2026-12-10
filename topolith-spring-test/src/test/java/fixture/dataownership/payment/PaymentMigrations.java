package fixture.dataownership.payment;

import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;

import liquibase.integration.spring.SpringLiquibase;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.h2.jdbcx.JdbcDataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationInitializer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.io.ResourceLoader;

public final class PaymentMigrations {
    private PaymentMigrations() { }

    public static class SharedFlyway {
        @Bean(defaultCandidate = false, initMethod = "migrate")
        Flyway sharedFlyway(DataSource source, ResourceLoader loader,
                @Value("${payment.schema:public}") String schema) {
            return flyway(source, loader).defaultSchema(schema).load();
        }
    }

    public static class OwnFlyway {
        @Bean(defaultCandidate = false) DataSource firstPayment() { return pool(); }
        @Bean(defaultCandidate = false) DataSource secondPayment() { return pool(); }

        @Bean(defaultCandidate = false, initMethod = "migrate")
        Flyway ownFlyway(@Qualifier("secondPayment") DataSource source, ResourceLoader loader) {
            return flyway(source, loader).load();
        }
    }

    public static class InitializerFlyway {
        @Bean(defaultCandidate = false) DataSource firstPayment() { return pool(); }
        @Bean(defaultCandidate = false) DataSource secondPayment() { return pool(); }

        @Bean(defaultCandidate = false)
        FlywayMigrationInitializer paymentInitializer(@Qualifier("secondPayment") DataSource source,
                ResourceLoader loader) {
            return new FlywayMigrationInitializer(flyway(source, loader).load());
        }
    }

    public static class LazyInitializerFlyway {
        @Bean(defaultCandidate = false) DataSource firstPayment() { return pool(); }
        @Bean(defaultCandidate = false) DataSource secondPayment() { return pool(); }

        @Bean(defaultCandidate = false) @Lazy
        FlywayMigrationInitializer paymentInitializer(@Qualifier("secondPayment") DataSource source,
                ResourceLoader loader) {
            return new FlywayMigrationInitializer(flyway(source, loader).load());
        }
    }

    public static class PlaceholderFlyway {
        @Bean(defaultCandidate = false, initMethod = "migrate")
        Flyway placeholderFlyway(DataSource source, ResourceLoader loader) {
            return flyway(source, loader).placeholders(Map.of("paymentTable", "payments"))
                    .placeholderPrefix("@{").load();
        }
    }

    public static class LiteralFlyway {
        @Bean(defaultCandidate = false, initMethod = "migrate")
        Flyway literalFlyway(DataSource source, ResourceLoader loader) {
            return flyway(source, loader).placeholderReplacement(false).load();
        }
    }

    public static class Liquibase {
        @Bean(defaultCandidate = false)
        SpringLiquibase paymentLiquibase(DataSource source,
                @Value("${payment.changelog:classpath:db/modules/payment/db.changelog-master.xml}") String changelog) {
            var runner = new SpringLiquibase();
            runner.setDataSource(source);
            runner.setChangeLog(changelog);
            runner.setChangeLogParameters(Map.of("paymentsTable", "payments"));
            return runner;
        }
    }

    private static FluentConfiguration flyway(DataSource source, ResourceLoader loader) {
        return Flyway.configure(loader.getClassLoader()).dataSource(source).locations("classpath:db/modules/payment");
    }

    private static DataSource pool() {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE");
        return source;
    }
}
