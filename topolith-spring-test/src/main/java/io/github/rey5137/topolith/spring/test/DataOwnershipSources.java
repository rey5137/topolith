package io.github.rey5137.topolith.spring.test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.regex.Pattern;
import javax.sql.DataSource;

import io.github.rey5137.topolith.core.Topology;
import io.github.rey5137.topolith.core.internal.TableOwnership.Claim;
import io.github.rey5137.topolith.spring.boot.internal.ListedContracts;
import io.github.rey5137.topolith.spring.boot.internal.ModuleMigrationDataSource;
import jakarta.persistence.EntityManagerFactory;
import org.springframework.aop.framework.AopProxyUtils;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.orm.jpa.EntityManagerFactoryInfo;
import org.springframework.util.ClassUtils;

final class DataOwnershipSources {
    private static final Pattern FORWARD_SCRIPT = Pattern.compile("(V\\d.*__.+|R__.+)\\.sql");

    private DataOwnershipSources() { }

    static List<Claim> claims(ConfigurableApplicationContext context, Topology topology,
            Map<String, DataSource> sources, BiConsumer<String, String> unresolved,
            BiConsumer<String, String> unreadable) {
        List<Claim> claims = new ArrayList<>();
        if (sources.isEmpty()) return claims;
        if (ClassUtils.isPresent("jakarta.persistence.EntityManagerFactory", context.getClassLoader())) {
            Jpa.collect(context, topology, sources, claims);
        }
        var runners = context.getBeansOfType(ModuleMigrationDataSource.class).values();
        var migrations = new MigrationOwnership(context, topology, unresolved, unreadable);
        for (String module : topology.internal()) {
            List<ModuleMigrationDataSource> own = runners.stream()
                    .filter(runner -> module.equals(runner.moduleId())).toList();
            if (migrations.collect(module, own, sources, claims)) continue;
            List<String> targets = own.isEmpty() ? defaultMigrationBeans(context, topology, sources, module)
                    : own.stream().map(ModuleMigrationDataSource::dataSource).map(source -> name(sources, source))
                            .filter(bean -> bean != null).distinct().toList();
            if (!targets.isEmpty()) collectConventionalSql(context, module, targets, claims, unresolved);
        }
        return claims;
    }

    private static void collectConventionalSql(ConfigurableApplicationContext context, String module,
            List<String> targets, List<Claim> claims, BiConsumer<String, String> unresolved) {
        String path = "db/modules/" + module + "/";
        try {
            for (var resource : context.getResources("classpath*:" + path + "**/*.sql")) {
                String file = resource.getFilename();
                if (file == null || !FORWARD_SCRIPT.matcher(file).matches()) continue;
                String text = resource.getContentAsString(StandardCharsets.UTF_8);
                for (String bean : targets) {
                    claims.addAll(TableClaims.fromSql(bean, module, resource.getDescription(), text, null, unresolved));
                }
            }
        } catch (IOException ex) {
            throw new UncheckedIOException("Cannot read migrations under " + path, ex);
        }
    }

    private static List<String> defaultMigrationBeans(ConfigurableApplicationContext context, Topology topology,
            Map<String, DataSource> sources, String module) {
        List<String> owned = sources.keySet().stream()
                .filter(bean -> module.equals(moduleOf(context, topology, bean))).toList();
        if (!owned.isEmpty()) return owned.size() == 1 ? owned : List.of();
        String fallback = name(sources, context.getBeanProvider(DataSource.class).getIfUnique());
        return fallback == null ? List.of() : List.of(fallback);
    }

    static String moduleOf(ConfigurableApplicationContext context, Topology topology, String bean) {
        var factory = context.getBeanFactory();
        if (!factory.containsBeanDefinition(bean)) return null;
        var definition = factory.getBeanDefinition(bean);
        var resolution = factory.getBeanProvider(ListedContracts.class).getIfUnique();
        if (resolution != null) return resolution.definitionOwner(definition).orElse(null);
        String type = definition.getBeanClassName();
        if (definition instanceof AnnotatedBeanDefinition annotated && annotated.getFactoryMethodMetadata() != null) {
            type = annotated.getFactoryMethodMetadata().getDeclaringClassName();
        }
        return type == null ? null : topology.ownerOfClass(type).orElse(null);
    }

    static String name(Map<String, DataSource> sources, DataSource target) {
        var seen = Collections.newSetFromMap(new IdentityHashMap<DataSource, Boolean>());
        while (target != null && seen.add(target)) {
            DataSource current = target;
            for (var entry : sources.entrySet()) {
                if (entry.getValue() == current) return entry.getKey();
            }
            List<String> matches = sources.entrySet().stream()
                    .filter(entry -> instrumentedTarget(entry.getValue()) == current).map(Map.Entry::getKey).toList();
            if (!matches.isEmpty()) return matches.size() == 1 ? matches.getFirst() : null;
            target = instrumentedTarget(current);
            if (target == null && ClassUtils.isPresent("org.springframework.jdbc.datasource.DelegatingDataSource",
                    current.getClass().getClassLoader())) {
                target = SpringJdbc.target(current);
            }
        }
        return null;
    }

    private static DataSource instrumentedTarget(DataSource source) {
        if (source instanceof OwnershipDataSource wrapper) return wrapper.delegate();
        return AopProxyUtils.getSingletonTarget(source) instanceof DataSource target ? target : null;
    }

    private static final class SpringJdbc {
        private static DataSource target(DataSource source) {
            return source instanceof DelegatingDataSource proxy ? proxy.getTargetDataSource() : null;
        }
    }

    private static final class Jpa {
        private static void collect(ConfigurableApplicationContext context, Topology topology,
                Map<String, DataSource> sources, List<Claim> claims) {
            boolean springOrm = ClassUtils.isPresent("org.springframework.orm.jpa.EntityManagerFactoryInfo",
                    context.getClassLoader());
            for (var factory : context.getBeansOfType(EntityManagerFactory.class).values()) {
                DataSource source = springOrm ? SpringJpa.dataSource(factory) : null;
                if (source == null) {
                    var properties = factory.getProperties();
                    Object configured = properties.get("jakarta.persistence.nonJtaDataSource");
                    if (configured == null) configured = properties.get("jakarta.persistence.jtaDataSource");
                    if (configured instanceof DataSource dataSource) source = dataSource;
                }
                String bean = name(sources, source);
                if (bean == null) continue;
                factory.getMetamodel().getEntities().forEach(entity -> TableClaims
                        .fromEntity(topology, bean, entity.getJavaType()).ifPresent(claims::add));
            }
        }
    }

    private static final class SpringJpa {
        private static DataSource dataSource(EntityManagerFactory factory) {
            return factory instanceof EntityManagerFactoryInfo info ? info.getDataSource() : null;
        }
    }
}
