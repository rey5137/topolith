package io.github.rey5137.topolith.tooling.internal;

import io.github.rey5137.topolith.tooling.AdoptionReport.Finding;
import io.github.rey5137.topolith.tooling.AdoptionReport.Step;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class AdoptionPersistence {
    private static final String BEAN = "Lorg/springframework/context/annotation/Bean;";
    private static final String DATA = "org/springframework/data/repository/";
    private static final Set<String> REPOSITORIES = Set.of(DATA + "Repository", DATA + "CrudRepository",
            DATA + "ListCrudRepository", DATA + "PagingAndSortingRepository", DATA + "ListPagingAndSortingRepository",
            DATA + "reactive/ReactiveCrudRepository", DATA + "reactive/ReactiveSortingRepository",
            "org/springframework/data/jpa/repository/JpaRepository");
    private static final Set<String> BEAN_TYPES = Set.of("javax/sql/DataSource", "com/zaxxer/hikari/HikariDataSource",
            "jakarta/persistence/EntityManagerFactory", "javax/persistence/EntityManagerFactory",
            "org/springframework/transaction/TransactionManager",
            "org/springframework/transaction/PlatformTransactionManager",
            "org/springframework/transaction/ReactiveTransactionManager",
            "org/springframework/jdbc/datasource/DataSourceTransactionManager",
            "org/springframework/jdbc/support/JdbcTransactionManager",
            "org/springframework/orm/jpa/JpaTransactionManager",
            "org/springframework/transaction/jta/JtaTransactionManager",
            "org/flywaydb/core/Flyway", "liquibase/integration/spring/SpringLiquibase");
    private static final Set<String> BOOT_BEAN_NAMES = Set.of("dataSource", "entityManagerFactory",
            "transactionManager", "flyway", "liquibase", "jdbcTemplate", "namedParameterJdbcTemplate", "jdbcClient");

    private AdoptionPersistence() { }

    static Step check(BytecodeIndex index, List<String> classes, String root, String id) throws IOException {
        List<Finding> findings = new ArrayList<>();
        boolean applicable = false;
        for (String name : classes) {
            ClassNode owner = index.get(name);
            if (owner == null) continue;
            String dotted = owner.name.replace('/', '.');
            for (var method : owner.methods) {
                var annotations = BytecodeIndex.annotations(method.visibleAnnotations, method.invisibleAnnotations);
                var bean = bean(index, annotations, new HashSet<>());
                if (bean == null) continue;
                Type returnType = Type.getReturnType(method.desc);
                if (returnType.getSort() != Type.OBJECT
                        || !matches(index, returnType.getInternalName(), BEAN_TYPES, new HashSet<>())) continue;
                applicable = true;
                if (Boolean.FALSE.equals(bean.get("defaultCandidate"))) continue;
                String beanName = beanName(bean, method.name);
                findings.add(AdoptionChecks.finding("persistence-bean",
                        "Persistence bean '" + beanName + "' is a default candidate.",
                        beanFix(id, beanName),
                        "bean", beanName, "type", returnType.getClassName(), "class", dotted));
            }

            boolean entity = annotated(owner, "Ljakarta/persistence/Entity;")
                    || annotated(owner, "Ljavax/persistence/Entity;");
            boolean repository = repository(index, owner);
            applicable |= entity || repository;
            if (BytecodeIndex.inside(owner, root)) continue;
            if (entity) findings.add(outside("entity", dotted, root));
            if (repository) findings.add(outside("repository", dotted, root));
        }
        return AdoptionChecks.step(4, "Persistence", applicable, findings);
    }

    private static String beanFix(String id, String beanName) {
        if (!BOOT_BEAN_NAMES.contains(beanName)) {
            return "Set @Bean(defaultCandidate = false) and inject the bean by qualifier.";
        }
        String qualifiedName = id + Character.toUpperCase(beanName.charAt(0)) + beanName.substring(1);
        return "Set @Bean(defaultCandidate = false), rename the bean to '" + qualifiedName
                + "', and inject it by that qualifier.";
    }

    private static Finding outside(String type, String dotted, String root) {
        return AdoptionChecks.finding("persistence-package", dotted + " is outside the module's packages.",
                "Move the " + type + " under " + root + " so the module can register it.",
                "bean", "", "type", type, "class", dotted);
    }

    private static boolean repository(BytecodeIndex index, ClassNode type) throws IOException {
        return (type.access & Opcodes.ACC_INTERFACE) != 0 && !annotated(type, "L" + DATA + "NoRepositoryBean;")
                && !REPOSITORIES.contains(type.name)
                && (annotated(type, "L" + DATA + "RepositoryDefinition;")
                || annotated(type, "Lorg/apache/ibatis/annotations/Mapper;")
                || matches(index, type.name, REPOSITORIES, new HashSet<>()));
    }

    private static boolean annotated(ClassNode type, String descriptor) {
        return BytecodeIndex.annotation(type, descriptor) != null;
    }

    private static boolean matches(BytecodeIndex index, String name, Set<String> targets, Set<String> seen)
            throws IOException {
        if (name == null || !seen.add(name)) return false;
        if (targets.contains(name)) return true;
        var type = index.get(name);
        if (type == null) return false;
        for (String parent : type.interfaces) {
            if (matches(index, parent, targets, seen)) return true;
        }
        return matches(index, type.superName, targets, seen);
    }

    private static Map<String, Object> bean(BytecodeIndex index, List<AnnotationNode> annotations, Set<String> seen)
            throws IOException {
        for (var annotation : annotations) {
            if (annotation.desc.equals(BEAN)) return attributes(annotation);
        }
        for (var annotation : annotations) {
            String descriptor = annotation.desc;
            if (!seen.add(descriptor) || descriptor.startsWith("Ljava/lang/annotation/")) continue;
            try {
                var type = index.get(descriptor.substring(1, descriptor.length() - 1));
                if (type == null) continue;
                var attributes = attributes(annotation);
                Map<String, AnnotationNode> parents = new LinkedHashMap<>();
                for (var parent : BytecodeIndex.annotationList(type)) {
                    var copy = new AnnotationNode(parent.desc);
                    copy.values = parent.values == null ? new ArrayList<>() : new ArrayList<>(parent.values);
                    parents.putIfAbsent(copy.desc, copy);
                }
                for (var member : type.methods) {
                    var alias = BytecodeIndex.annotation(member, BytecodeIndex.ALIAS_FOR);
                    if (alias == null) continue;
                    var target = parents.get(BytecodeIndex.value(alias, "annotation"));
                    if (target == null) continue;
                    String key = BytecodeIndex.value(alias, "attribute");
                    if (key.isEmpty()) key = BytecodeIndex.value(alias, "value");
                    if (key.isEmpty()) key = member.name;
                    Object value = attributes.getOrDefault(member.name, member.annotationDefault);
                    if (value == null) continue;
                    var effective = attributes(target);
                    effective.put(key, value);
                    target.values.clear();
                    effective.forEach((name, attribute) -> {
                        target.values.add(name);
                        target.values.add(attribute);
                    });
                }
                var effective = bean(index, List.copyOf(parents.values()), seen);
                if (effective != null) return effective;
            } finally {
                seen.remove(descriptor);
            }
        }
        return null;
    }

    private static Map<String, Object> attributes(AnnotationNode annotation) {
        Map<String, Object> attributes = new LinkedHashMap<>();
        if (annotation.values != null) {
            for (int i = 0; i < annotation.values.size(); i += 2) {
                attributes.put((String) annotation.values.get(i), annotation.values.get(i + 1));
            }
        }
        return attributes;
    }

    private static String beanName(Map<String, Object> bean, String fallback) {
        for (String attribute : List.of("name", "value")) {
            if (bean.get(attribute) instanceof List<?> names && !names.isEmpty()) {
                return names.getFirst().toString();
            }
        }
        return fallback;
    }
}
