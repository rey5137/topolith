package io.github.rey5137.topolith.spring.test;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import javax.sql.DataSource;

import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.core.Topology;
import io.github.rey5137.topolith.core.internal.TableOwnership;
import io.github.rey5137.topolith.core.internal.TableOwnership.Claim;
import io.github.rey5137.topolith.core.internal.TableOwnership.Name;
import io.github.rey5137.topolith.core.internal.TableOwnership.Naming;
import io.github.rey5137.topolith.core.internal.SqlHitEvidence;
import io.github.rey5137.topolith.spring.test.StatementAttribution.Attribution;
import net.sf.jsqlparser.JSQLParserException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aot.AotDetector;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.SmartInstantiationAwareBeanPostProcessor;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.event.AfterTestClassEvent;

final class DataOwnership implements SmartInstantiationAwareBeanPostProcessor, ApplicationContextAware,
        SmartInitializingSingleton,
        ApplicationListener<AfterTestClassEvent> {
    private static final Logger LOG = LoggerFactory.getLogger(DataOwnership.class);
    private static final String PROPERTY = "topolith.test.data-ownership";
    private static final String BEAN = DataOwnership.class.getName();

    private enum Mode { FAIL, WARN, OFF }

    private ConfigurableApplicationContext context;
    private Mode mode;
    private boolean strict;
    private boolean freeze;
    private boolean prune;
    private StatementAttribution attribution;
    private final Map<String, Integer> preActivation = new TreeMap<>();
    private final Map<String, Integer> unparsed = new TreeMap<>();
    private final Map<String, Integer> unattributed = new TreeMap<>();
    private final Map<String, Integer> unresolvedMigrations = new TreeMap<>();
    private final Map<String, Integer> unreadableMigrations = new TreeMap<>();
    private volatile Active active;

    @Override public void setApplicationContext(ApplicationContext applicationContext) {
        context = (ConfigurableApplicationContext) applicationContext;
        mode = mode(context);
        strict = "fail".equals(context.getEnvironment().getProperty(PROPERTY + ".unparsed"));
        freeze = mode == Mode.WARN && context.getEnvironment().getProperty(PROPERTY + ".freeze", Boolean.class, false);
        prune = mode == Mode.WARN && context.getEnvironment().getProperty(PROPERTY + ".prune", Boolean.class, false);
        attribution = new StatementAttribution(context.getBeanFactory());
    }

    static void install(ConfigurableApplicationContext context) {
        if (AotDetector.useGeneratedArtifacts()) return;
        context.addBeanFactoryPostProcessor(beans -> {
            if (beans.getBeanNamesForType(Topology.class, true, false).length == 0) return;
            if (mode(context) == Mode.OFF) return;
            var definition = new RootBeanDefinition(DataOwnership.class);
            ((BeanDefinitionRegistry) beans).registerBeanDefinition(BEAN, definition);
        });
    }

    private static Mode mode(ConfigurableApplicationContext context) {
        return Binder.get(context.getEnvironment()).bind(PROPERTY, Mode.class).orElse(Mode.FAIL);
    }

    @Override public Class<?> determineBeanType(Class<?> type, String name) {
        if (mode == Mode.OFF || !DataSource.class.isAssignableFrom(type)) return type;
        return OwnershipDataSource.proxyType(type);
    }

    @Override public Object postProcessAfterInitialization(Object bean, String name) {
        if (mode == Mode.OFF || !(bean instanceof DataSource source)) return bean;
        Class<?> type = source.getClass();
        var factory = context.getBeanFactory();
        if (AotDetector.useGeneratedArtifacts() && factory.containsBeanDefinition(name)) {
            // AOT can generate only the subclass of the type exposed by the bean definition.
            type = factory.getMergedBeanDefinition(name).getResolvableType().resolve(DataSource.class);
        }
        return OwnershipDataSource.instrument(source, type, name, this);
    }

    @Override public void afterSingletonsInstantiated() {
        if (mode == Mode.OFF) return;
        Topology topology = context.getBean(Topology.class);
        Map<String, DataSource> sources = context.getBeansOfType(DataSource.class);
        Map<String, Naming> naming = new TreeMap<>();
        List<Claim> claims = DataOwnershipSources.claims(context, topology, sources,
                (bean, name) -> count(unresolvedMigrations, bean, name),
                this::unreadableRunner);
        for (String bean : claims.stream().map(Claim::dataSource).distinct().toList()) {
            try (Connection connection = sources.get(bean).getConnection()) {
                naming.put(bean, Naming.from(connection));
            } catch (SQLException ex) {
                throw new IllegalStateException("Cannot resolve table names for DataSource '" + bean + "'", ex);
            }
        }
        boolean singleSource = sources.size() == 1;
        var recorder = context.getBeanProvider(ModuleCallRecorder.class).getIfAvailable();
        active = new Active(topology, new TableOwnership(topology, claims, naming),
                new TableBaselines(context.getClassLoader(), topology.internal(), singleSource, freeze, prune),
                recorder, singleSource);
    }

    void check(String source, Connection connection, List<String> statements) throws SQLException {
        Active ready = active;
        if (statements.isEmpty()) return;
        if (ready == null) {
            statements.stream().filter(Objects::nonNull).forEach(sql -> count(preActivation, source, sql));
            return;
        }
        Attribution attribution = this.attribution.resolve(ready.topology());
        Naming naming = attribution.module() == null ? new Naming("", false, false) : Naming.from(connection);
        TopolithException failure = null;
        for (String sql : statements) {
            if (sql == null) continue;
            if (attribution.module() == null) count(unattributed, source, sql);
            Collection<Name> tables;
            try {
                tables = SqlTables.read(sql, naming);
            } catch (JSQLParserException | UnsupportedOperationException ex) {
                count(unparsed, source, sql);
                if (strict && mode == Mode.FAIL && failure == null) {
                    failure = new TopolithException(new Diagnostic(TopolithCode.TL0101,
                            "Cannot parse SQL on DataSource '" + source + "': " + sql,
                            "Use SQL the parser can read or remove " + PROPERTY + ".unparsed=fail."));
                }
                continue;
            }
            if (attribution.module() == null || tables.isEmpty()) continue;
            for (Name table : tables) {
                var identity = naming.identify(source, table);
                String owner = ready.ownership().owner(identity).orElse(null);
                if (owner == null || owner.equals(attribution.module())) continue;
                boolean frozen = ready.baselines().observe(attribution.module(), identity);
                if (ready.recorder() != null) {
                    ready.recorder().recordSql(context.getEnvironment(), new SqlHitEvidence.Key(attribution.module(),
                            source, identity.resolvedName(), owner, attribution.frame(), ready.singleSource()));
                }
                if (frozen) continue;
                var diagnostic = new Diagnostic(TopolithCode.TL0100, "Module '" + attribution.module()
                        + "' touched table '" + identity.resolvedName() + "' on DataSource '" + source
                        + "', owned by '" + owner + "', at " + attribution.frame() + ". SQL: " + sql,
                        "Access the table through its owner.");
                if (mode == Mode.WARN) LOG.warn("{}", new TopolithException(diagnostic).getMessage());
                else if (failure == null) failure = new TopolithException(diagnostic);
            }
        }
        if (failure != null) throw failure;
    }

    private synchronized void count(Map<String, Integer> counts, String source, String sql) {
        counts.merge("DataSource '" + source + "': " + sql, 1, Integer::sum);
    }

    private synchronized void unreadableRunner(String runner, String reason) {
        unreadableMigrations.merge("Runner '" + runner + "': " + reason, 1, Integer::sum);
    }

    @Override public synchronized void onApplicationEvent(AfterTestClassEvent event) {
        logSummary("Pre-activation SQL statements", preActivation);
        logSummary("Unparsed SQL statements", unparsed);
        logSummary("Unattributed SQL statements", unattributed);
        logSummary("Unresolved migration table names", unresolvedMigrations);
        logSummary("Unreadable migration runners", unreadableMigrations);
        Active ready = active;
        if (ready != null) {
            List<String> stale = ready.baselines().stale();
            if (!stale.isEmpty()) LOG.info("Stale table baseline pairs ({}): {}", stale.size(), stale);
        }
    }

    private static void logSummary(String label, Map<String, Integer> counts) {
        if (counts.isEmpty()) return;
        LOG.info("{} ({}): {}", label, counts.values().stream().mapToInt(Integer::intValue).sum(),
                counts);
        counts.clear();
    }

    private record Active(Topology topology, TableOwnership ownership, TableBaselines baselines,
                          ModuleCallRecorder recorder, boolean singleSource) { }
}
