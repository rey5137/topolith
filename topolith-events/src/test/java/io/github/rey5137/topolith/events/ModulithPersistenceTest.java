package io.github.rey5137.topolith.events;

import java.time.Clock;
import java.util.UUID;
import java.util.stream.Stream;

import javax.sql.DataSource;

import io.github.rey5137.topolith.spring.boot.internal.EventExternalizationSource;
import org.h2.jdbcx.JdbcConnectionPool;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.modulith.events.config.EnablePersistentDomainEvents;
import org.springframework.modulith.events.core.EventPublicationRegistry;
import org.springframework.modulith.events.core.EventPublicationRepository;
import org.springframework.modulith.events.core.EventSerializer;
import org.springframework.modulith.events.core.PublicationTargetIdentifier;
import org.springframework.modulith.events.support.EventExternalizerModuleListener;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

public class ModulithPersistenceTest {
    @Configuration(proxyBeanMethods = false)
    @EnablePersistentDomainEvents
    public static class Database {
        @Bean(destroyMethod = "dispose") JdbcConnectionPool dataSource() {
            var source = JdbcConnectionPool.create("jdbc:h2:mem:" + UUID.randomUUID(), "sa", "");
            new ResourceDatabasePopulator(new ClassPathResource(
                    "org/springframework/modulith/events/jdbc/schemas/v2/schema-h2.sql")).execute(source);
            return source;
        }
        @Bean JdbcTemplate jdbcTemplate(DataSource source) { return new JdbcTemplate(source); }
        @Bean Clock clock() { return Clock.systemUTC(); }
        @Bean EventSerializer eventSerializer() {
            var mapper = new JsonMapper();
            return new EventSerializer() {
                @Override public Object serialize(Object event) { return mapper.writeValueAsString(event); }
                @Override public <T> T deserialize(Object serialized, Class<T> type) {
                    return mapper.readValue(serialized.toString(), type);
                }
            };
        }
    }

    @Test void ac_evt_35_listener_transactions_commit_and_rollback_independently() throws Exception {
        new ApplicationContextRunner().withUserConfiguration(Database.class)
                .withConfiguration(AutoConfigurations.of(Class.forName("org.springframework.modulith.events.jdbc."
                        + "JdbcEventPublicationAutoConfiguration"))).run(context -> {
                    assertThat(context).hasNotFailed();
                    var jdbc = context.getBean(JdbcTemplate.class);
                    jdbc.execute("CREATE TABLE listener_completion (id INTEGER PRIMARY KEY)");
                    var manager = new DataSourceTransactionManager(context.getBean(DataSource.class));
                    var transaction = new TransactionTemplate(manager);
                    var independent = new TransactionTemplate(manager);
                    independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
                    transaction.executeWithoutResult(status -> {
                        jdbc.update("INSERT INTO listener_completion VALUES (1)");
                        independent.executeWithoutResult(other ->
                                jdbc.update("INSERT INTO listener_completion VALUES (2)"));
                        status.setRollbackOnly();
                    });
                    assertThat(jdbc.queryForList("SELECT id FROM listener_completion", Integer.class))
                            .containsExactly(2);
                });
    }

    @Test void ac_evt_24_ac_evt_25_persistent_registry_resubmits_original_envelope_and_context() throws Exception {
        var source = new ModulithAdapterTest.Source();
        new ApplicationContextRunner().withUserConfiguration(Database.class)
                .withConfiguration(AutoConfigurations.of(TopolithModulithAutoConfiguration.class,
                        Class.forName("org.springframework.modulith.events.jdbc."
                                + "JdbcEventPublicationAutoConfiguration")))
                .withBean(EventExternalizationSource.class, () -> source).run(context -> {
                    assertThat(context).hasNotFailed();
                    var registry = context.getBean(EventPublicationRegistry.class);
                    var repository = context.getBean(EventPublicationRepository.class);
                    registry.store(ModulithAdapterTest.ENVELOPE,
                            Stream.of(PublicationTargetIdentifier.of("topolithEventExternalizer")));
                    // Reload through JDBC's serializer, rather than resubmitting the in-memory original.
                    var persisted = repository.findIncompletePublications().getFirst().getEvent();
                    assertThat(persisted).isEqualTo(ModulithAdapterTest.ENVELOPE)
                            .isNotSameAs(ModulithAdapterTest.ENVELOPE);
                    source.result.complete(null);
                    context.getBean(EventExternalizerModuleListener.class).externalize(persisted).join();
                    assertThat(source.sent).isEqualTo(ModulithAdapterTest.ENVELOPE);
                    assertThat(source.sent.headers()).containsEntry("topolith-trace", "captured");
                    assertThat(source.sent.payload()).isEqualTo("{\"id\":7}");
                    assertThat(source.target).isEqualTo(ModulithAdapterTest.TYPE);
                });
    }
}
