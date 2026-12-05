package io.github.rey5137.topolith.tooling;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Collectors;
import java.util.function.Consumer;

import io.github.rey5137.topolith.tooling.ExtractionReport.Finding;
import io.github.rey5137.topolith.tooling.ExtractionReport.Kind;
import io.github.rey5137.topolith.tooling.ExtractionReport.Severity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;

import static io.github.rey5137.topolith.tooling.ExtractionReportWritersTest.evidence;
import static org.junit.jupiter.api.Assertions.*;

class ExtractionReportBlockersTest {
    private static final String ORDER = "fixture.reportblockers.order.OrderModule$";
    private static final String ORDER_API = "fixture.reportblockers.order.api.OrderApi$";
    private static final String EVENTS = "fixture.reportblockers.order.api.OrderEvents$";
    private static final String PAYMENT = "fixture.reportblockers.payment.PaymentModule$";
    private static final String PAYMENT_API = "fixture.reportblockers.payment.api.PaymentApi$";
    @TempDir Path temp;

    private Path fixture() throws IOException {
        Path output = temp.resolve("host");
        copy(Path.of("src/test/resources/blocker-fixture"), output);
        Path compiled = Path.of("target/test-classes/fixture/reportblockers");
        copy(compiled, output.resolve("fixture/reportblockers"));
        Map<String, String> tables = Map.ofEntries(
                Map.entry(ORDER + "SharedEntity", "shared_orders"),
                Map.entry(PAYMENT + "SharedEntity", "shared_orders"),
                Map.entry(ORDER + "NamedEntity", "named_orders"),
                Map.entry(PAYMENT + "NamedEntity", "named_orders"),
                Map.entry(ORDER + "DefaultEntity", ""), Map.entry(PAYMENT + "DefaultEntity", ""),
                Map.entry(ORDER + "ValueEntity", "values"), Map.entry(ORDER + "OwnEntity", "own_orders"),
                Map.entry(ORDER + "PrivateEntity", "private_orders"),
                Map.entry(ORDER + "CaseEntity", "case_orders"), Map.entry(PAYMENT + "CaseEntity", "CASE_ORDERS"));
        try (var paths = Files.walk(output.resolve("fixture"))) {
            for (Path path : paths.filter(file -> file.toString().endsWith(".class")).toList()) {
                ClassNode node = new ClassNode();
                new ClassReader(Files.readAllBytes(path)).accept(node, 0);
                String name = node.name.replace('/', '.');
                if (tables.containsKey(name)) {
                    var entity = annotation("jakarta.persistence.Entity");
                    // NamedEntity exercises @Entity(name); SharedEntity proves @Table overrides @Entity.
                    if (name.endsWith("NamedEntity")) {
                        entity.values = new ArrayList<>(List.of("name", tables.get(name)));
                    }
                    if (name.endsWith("SharedEntity")) entity.values = new ArrayList<>(List.of("name", "ignored"));
                    node.visibleAnnotations = new ArrayList<>(List.of(entity));
                    if (!name.endsWith("NamedEntity") && !tables.get(name).isEmpty()) {
                        var table = annotation("jakarta.persistence.Table");
                        table.values = new ArrayList<>(List.of("name", tables.get(name)));
                        node.visibleAnnotations.add(table);
                    }
                }
                if (name.equals(ORDER + "Controller")) {
                    node.visibleAnnotations = new ArrayList<>(List.of(
                            annotation(ORDER + "ControllerAlias")));
                }
                if (name.equals(ORDER + "ControllerAlias")) {
                    node.visibleAnnotations = new ArrayList<>(List.of(
                            annotation("org.springframework.web.bind.annotation.RestController")));
                }
                if (name.startsWith(ORDER_API) || name.equals(PAYMENT_API + "Called")) {
                    for (var method : node.methods) {
                        if (Set.of("load", "accept", "unusedBound", "entity", "unserved", "good", "call")
                                .contains(method.name)) {
                            method.visibleAnnotations = new ArrayList<>(List.of(
                                    annotation("org.springframework.web.service.annotation.GetExchange")));
                        }
                    }
                }
                ClassWriter writer = new ClassWriter(0);
                node.accept(writer);
                Files.write(path, writer.toByteArray());
            }
        }
        return output;
    }

    private static AnnotationNode annotation(String name) {
        return new AnnotationNode("L" + name.replace('.', '/') + ";");
    }

    private static void copy(Path source, Path output) throws IOException {
        try (var paths = Files.walk(source)) {
            for (Path file : paths.filter(Files::isRegularFile).toList()) {
                Path target = output.resolve(source.relativize(file));
                Files.createDirectories(target.getParent());
                Files.copy(file, target);
            }
        }
    }

    private List<Finding> analyze(Path host) throws IOException {
        return ExtractionReport.analyze(List.of(host), "order", ExtractionReport.Options.defaults()).findings();
    }

    private List<Finding> kind(List<Finding> findings, Kind kind) {
        return findings.stream().filter(finding -> finding.kind() == kind).toList();
    }

    /** Evidence roles in their order, then the class and member lists in analysis order (D-223). */
    private static String key(Kind kind, Map<String, String> evidence, List<String> classes, List<String> members) {
        return kind + " " + List.copyOf(evidence.entrySet()) + " " + classes + " " + members;
    }

    private static String key(Finding finding) {
        return key(finding.kind(), finding.evidence(), finding.classes(), finding.members());
    }

    private static String frozen(String from, String to) {
        return key(Kind.FROZEN_NON_API_REFERENCE, evidence("from", from, "to", to), List.of(from, to), List.of());
    }

    @Test
    void ac_rep_06_frozen_non_api_dependencies_cross_both_directions_but_removed_and_api_entries_do_not()
            throws IOException {
        var findings = kind(analyze(fixture()), Kind.FROZEN_NON_API_REFERENCE);
        assertEquals(Set.of(frozen(ORDER + "Outbound", PAYMENT + "Internal"),
                        frozen(PAYMENT + "Inbound", ORDER + "Internal")),
                findings.stream().map(ExtractionReportBlockersTest::key).collect(Collectors.toSet()));
        assertEquals(2, findings.size());
    }

    private static Set<String> prohibitedKeys() {
        return Set.of(
                prohibited(ORDER_API + "Provided", "java.io.InputStream",
                        ORDER_API + "Provided#load()Ljava/io/InputStream;"),
                prohibited(ORDER_API + "Provided", "java.io.InputStream",
                        ORDER_API + "Provided#accept([Ljava/io/InputStream;)V"),
                prohibited(ORDER_API + "Provided", "java.io.InputStream",
                        ORDER_API + "Provided#helper()Ljava/io/InputStream;"),
                prohibited(PAYMENT_API + "Required", "java.io.InputStream",
                        PAYMENT_API + "Required#required()Ljava/io/InputStream;"),
                prohibited(PAYMENT_API + "Referenced", "java.io.InputStream",
                        PAYMENT_API + "Referenced#referenced()Ljava/io/InputStream;"),
                prohibited(ORDER_API + "Generic", "java.io.InputStream", "super-interface"),
                prohibited(EVENTS + "GenericInheritedEvent", "java.io.InputStream", ORDER + "GenericEventBase#values"),
                prohibited(ORDER_API + "Frozen", ORDER + "ValueEntity", ORDER_API + "Frozen#entity()Ljava/util/List;"),
                prohibited(PAYMENT_API + "Called", "java.util.stream.Stream",
                        PAYMENT_API + "Called#call()Ljava/util/stream/Stream;"),
                prohibited(EVENTS + "PublishedEvent", "java.util.stream.Stream", EVENTS + "PublishedEvent#values"),
                prohibited(EVENTS + "InheritedEvent", "java.io.InputStream", ORDER + "EventBase#inherited"),
                prohibited(PAYMENT_API + "ListenedEvent", "java.io.InputStream",
                        PAYMENT_API + "ListenedEvent#streams"));
    }

    private static String prohibited(String subject, String type, String member) {
        // Every seeded event type's name ends in Event; every other subject is a contract.
        String role = subject.endsWith("Event") ? "event" : "contract";
        return key(Kind.PROHIBITED_TYPE, evidence(role, subject, "type", type, "member", member),
                List.of(subject, type), List.of(member));
    }

    @Test
    void ac_rep_07_provided_called_published_listened_generic_inherited_and_frozen_types_are_blockers()
            throws IOException {
        Path host = fixture();
        var findings = kind(analyze(host), Kind.PROHIBITED_TYPE);
        assertEquals(prohibitedKeys(), findings.stream().map(ExtractionReportBlockersTest::key)
                .collect(Collectors.toSet()));
        assertEquals(prohibitedKeys().size(), findings.size());
        Files.delete(host.resolve("META-INF/topolith/baseline/order.txt"));
        assertEquals(findings, kind(analyze(host), Kind.PROHIBITED_TYPE));
    }

    @Test
    void ac_rep_07_direct_calls_and_method_references_are_checked_without_a_requires_entry() throws IOException {
        Path host = fixture();
        Path descriptor = host.resolve("META-INF/topolith/modules/order.properties");
        Files.writeString(descriptor, Files.readString(descriptor).replace("requires=payment", "requires="));
        Set<String> expected = new HashSet<>(prohibitedKeys());
        expected.remove(prohibited(PAYMENT_API + "Required", "java.io.InputStream",
                PAYMENT_API + "Required#required()Ljava/io/InputStream;"));
        var findings = kind(analyze(host), Kind.PROHIBITED_TYPE);
        assertEquals(expected, findings.stream().map(ExtractionReportBlockersTest::key).collect(Collectors.toSet()));
        assertEquals(expected.size(), findings.size());
    }

    @Test
    void ac_rep_08_both_unroutable_conditions_report_once_per_method() throws IOException {
        var findings = kind(analyze(fixture()), Kind.UNROUTABLE_CONTRACT);
        assertEquals(3, findings.size());
        assertEquals(Set.of(ORDER_API + "MissingExchange#missing()Ljava/lang/String;",
                        ORDER_API + "NonHandler#unserved()Ljava/lang/String;",
                        ORDER_API + "Both#missingBoth()Ljava/lang/String;"),
                findings.stream().flatMap(finding -> finding.members().stream()).collect(Collectors.toSet()));
        assertTrue(findings.stream().filter(finding -> finding.classes().contains(ORDER_API + "MissingExchange"))
                .allMatch(finding -> finding.message().contains("TL0026") && !finding.message().contains("TL0044")));
        assertTrue(findings.stream().filter(finding -> finding.classes().contains(ORDER_API + "NonHandler"))
                .allMatch(finding -> finding.message().contains("TL0044") && !finding.message().contains("TL0026")));
        assertTrue(findings.stream().filter(finding -> finding.classes().contains(ORDER_API + "Both"))
                .allMatch(finding -> finding.message().contains("TL0026") && finding.message().contains("TL0044")));
    }

    private void edit(Path host, String name, Consumer<ClassNode> change) throws IOException {
        Path file = host.resolve(name.replace('.', '/') + ".class");
        ClassNode node = new ClassNode();
        new ClassReader(Files.readAllBytes(file)).accept(node, 0);
        change.accept(node);
        ClassWriter writer = new ClassWriter(0);
        node.accept(writer);
        Files.write(file, writer.toByteArray());
    }

    @Test
    void ac_rep_07_called_api_interfaces_must_match_the_peers_explicit_provides() throws IOException {
        var findings = kind(analyze(fixture()), Kind.PROHIBITED_TYPE);
        assertEquals(prohibitedKeys(), findings.stream().map(ExtractionReportBlockersTest::key)
                .collect(Collectors.toSet()));
        assertFalse(findings.stream().anyMatch(finding -> finding.classes().contains(PAYMENT_API + "Unprovided")));
    }

    @Test
    void ac_rep_07_used_class_bounds_and_inherited_method_bindings_are_resolved() throws IOException {
        Path host = fixture();
        Path descriptor = host.resolve("META-INF/topolith/modules/order.properties");
        String text = Files.readString(descriptor).replace("provides=", "provides=" + ORDER_API + "Bounded,"
                + ORDER_API + "BoundChild,");
        Files.writeString(descriptor, text);
        var findings = kind(analyze(host), Kind.PROHIBITED_TYPE);
        assertTrue(findings.stream().map(ExtractionReportBlockersTest::key).anyMatch(prohibited(
                ORDER_API + "Bounded", "java.io.InputStream", ORDER_API + "Bounded#bound()Ljava/util/List;")::equals));
        assertTrue(findings.stream().map(ExtractionReportBlockersTest::key).anyMatch(prohibited(
                ORDER_API + "BoundChild", "java.io.InputStream",
                ORDER_API + "GenericLoad#inherited()Ljava/util/List;")::equals));
    }

    @Test
    void ac_rep_08_redeclared_object_methods_are_excluded_from_route_checks() throws IOException {
        assertTrue(kind(analyze(fixture()), Kind.UNROUTABLE_CONTRACT).stream()
                .noneMatch(finding -> finding.classes().contains(ORDER_API + "Good")));
    }

    @Test
    void ac_rep_08_class_retained_composed_http_annotations_are_not_runtime_mappings() throws IOException {
        Path host = fixture();
        edit(host, ORDER + "InvisibleExchange", node -> node.visibleAnnotations = new ArrayList<>(List.of(
                annotation("org.springframework.web.service.annotation.HttpExchange"))));
        edit(host, ORDER_API + "Parent", node -> node.methods.stream().filter(method -> method.name.equals("good"))
                .forEach(method -> {
                    method.visibleAnnotations = null;
                    method.invisibleAnnotations = new ArrayList<>(List.of(annotation(ORDER + "InvisibleExchange")));
                }));
        var finding = kind(analyze(host), Kind.UNROUTABLE_CONTRACT).stream()
                .filter(value -> value.members().stream().anyMatch(member -> member.contains("#good()")))
                .findFirst().orElseThrow();
        assertTrue(finding.message().contains("TL0026"));
        assertFalse(finding.message().contains("TL0044"));
    }

    @Test
    void ac_rep_08_invisible_controller_meta_annotations_do_not_create_handlers() throws IOException {
        Path host = fixture();
        edit(host, ORDER + "ControllerAlias", node -> {
            node.invisibleAnnotations = node.visibleAnnotations;
            node.visibleAnnotations = null;
        });
        var finding = kind(analyze(host), Kind.UNROUTABLE_CONTRACT).stream()
                .filter(value -> value.members().stream().anyMatch(member -> member.contains("#good()")))
                .findFirst().orElseThrow();
        assertTrue(finding.message().contains("TL0044"));
        assertFalse(finding.message().contains("TL0026"));
    }

    @Test
    void ac_rep_07_called_public_interfaces_remain_contracts_when_peer_provides_is_empty() throws IOException {
        Path host = fixture();
        Path descriptor = host.resolve("META-INF/topolith/modules/payment.properties");
        Files.writeString(descriptor, Files.readString(descriptor).replaceAll("(?m)^provides=.*$", "provides="));
        assertTrue(kind(analyze(host), Kind.PROHIBITED_TYPE).stream().map(ExtractionReportBlockersTest::key)
                .anyMatch(prohibited(PAYMENT_API + "Unprovided", "java.io.InputStream",
                        PAYMENT_API + "Unprovided#unprovided()Ljava/io/InputStream;")::equals));
    }

    @Test
    void ac_rep_08_invisible_http_meta_annotations_do_not_create_mappings() throws IOException {
        Path host = fixture();
        edit(host, ORDER + "InvisibleExchange", node -> node.invisibleAnnotations = new ArrayList<>(List.of(
                annotation("org.springframework.web.service.annotation.HttpExchange"))));
        edit(host, ORDER_API + "Parent", node -> node.methods.stream().filter(method -> method.name.equals("good"))
                .forEach(method -> method.visibleAnnotations = new ArrayList<>(List.of(
                        annotation(ORDER + "InvisibleExchange")))));
        var finding = kind(analyze(host), Kind.UNROUTABLE_CONTRACT).stream()
                .filter(value -> value.members().stream().anyMatch(member -> member.contains("#good()")))
                .findFirst().orElseThrow();
        assertTrue(finding.message().contains("TL0026"));
        assertFalse(finding.message().contains("TL0044"));
    }

    @Test
    void ac_rep_08_invisible_controller_annotations_do_not_create_handlers() throws IOException {
        Path host = fixture();
        edit(host, ORDER + "Controller", node -> {
            node.invisibleAnnotations = node.visibleAnnotations;
            node.visibleAnnotations = null;
        });
        var finding = kind(analyze(host), Kind.UNROUTABLE_CONTRACT).stream()
                .filter(value -> value.members().stream().anyMatch(member -> member.contains("#good()")))
                .findFirst().orElseThrow();
        assertTrue(finding.message().contains("TL0044"));
        assertFalse(finding.message().contains("TL0026"));
    }

    private static Set<String> sharedKeys() {
        Set<String> expected = new HashSet<>();
        for (var entry : Map.of("SharedEntity", "shared_orders", "NamedEntity", "named_orders",
                "DefaultEntity", "DefaultEntity").entrySet()) {
            expected.add(key(Kind.SHARED_TABLE, evidence("table", entry.getValue(), "entity",
                    ORDER + entry.getKey(), "other-entity", PAYMENT + entry.getKey()),
                    List.of(ORDER + entry.getKey(), PAYMENT + entry.getKey()), List.of(entry.getValue())));
        }
        for (var entry : Map.of("V1__shared.sql", List.of("SharedEntity", "NamedEntity"),
                "changelog.xml", List.of("DefaultEntity"), "changelog.yaml", List.of("NamedEntity"),
                "changelog.json", List.of("SharedEntity")).entrySet()) {
            for (String entity : entry.getValue()) {
                String table = Map.of("SharedEntity", "shared_orders", "NamedEntity", "named_orders",
                        "DefaultEntity", "DefaultEntity").get(entity);
                String migration = "db/shared/" + entry.getKey();
                expected.add(key(Kind.SHARED_TABLE, evidence("table", table, "entity", ORDER + entity,
                        "migration", migration), List.of(ORDER + entity), List.of(table, migration)));
            }
        }
        return expected;
    }

    @Test
    void ac_rep_09_exact_entity_names_and_outside_migrations_exclude_owned_case_different_and_comment_matches()
            throws IOException {
        Path host = fixture();
        var findings = kind(analyze(host), Kind.SHARED_TABLE);
        assertEquals(sharedKeys(), findings.stream().map(ExtractionReportBlockersTest::key)
                .collect(Collectors.toSet()));
        assertEquals(sharedKeys().size(), findings.size());
    }

    @Test
    void ac_rep_19_full_blocker_set_equals_seeded_evidence_in_directory_and_jar() throws IOException {
        Path host = fixture();
        Set<String> expected = new HashSet<>(prohibitedKeys());
        expected.addAll(sharedKeys());
        expected.add(frozen(ORDER + "Outbound", PAYMENT + "Internal"));
        expected.add(frozen(PAYMENT + "Inbound", ORDER + "Internal"));
        for (var entry : Map.of("MissingExchange", "missing", "NonHandler", "unserved", "Both", "missingBoth")
                .entrySet()) {
            String contract = ORDER_API + entry.getKey();
            String member = contract + "#" + entry.getValue() + "()Ljava/lang/String;";
            expected.add(key(Kind.UNROUTABLE_CONTRACT, evidence("contract", contract, "member", member),
                    List.of(contract), List.of(member)));
        }
        List<Finding> all = analyze(host);
        List<Finding> findings = all.stream().filter(finding -> finding.severity() == Severity.BLOCKER).toList();
        assertEquals(25, findings.size());
        assertEquals(4, all.size() - findings.size());
        assertEquals(1, kind(all, Kind.EVENT_BOUNDARY).size());
        assertEquals(1, kind(all, Kind.REQUIRED_PEER).size());
        List<Finding> costs = kind(all, Kind.REMOTE_CALL_SITE);
        assertEquals(2, costs.size());
        assertEquals(Set.of(PAYMENT_API + "Called", PAYMENT_API + "Referenced"), costs.stream()
                .flatMap(finding -> finding.classes().stream()).filter(name -> name.startsWith(PAYMENT_API))
                .collect(Collectors.toSet()));
        assertTrue(costs.stream().allMatch(finding -> finding.severity() == Severity.COST
                && finding.message().startsWith("1 call sites")));
        assertEquals(expected, findings.stream().map(ExtractionReportBlockersTest::key).collect(Collectors.toSet()));
        assertEquals(expected.size(), findings.size());
        for (Finding finding : findings) {
            assertEquals(Severity.BLOCKER, finding.severity());
            assertFalse(finding.classes().isEmpty());
            assertFalse(finding.message().isBlank());
            assertFalse(finding.fix().isBlank());
            if (finding.kind() != Kind.FROZEN_NON_API_REFERENCE) assertFalse(finding.members().isEmpty());
        }
        assertEquals(all, analyze(host));
        Path jar = temp.resolve("host.jar");
        try (var out = new JarOutputStream(Files.newOutputStream(jar)); var paths = Files.walk(host)) {
            for (Path file : paths.filter(Files::isRegularFile).sorted().toList()) {
                out.putNextEntry(new JarEntry(host.relativize(file).toString()));
                Files.copy(file, out);
                out.closeEntry();
            }
        }
        // No host path reaches a finding, so a packaged host yields the identical report.
        assertEquals(all, analyze(jar));
        String json = ReportWriters.json(ExtractionReport.analyze(List.of(host), "order",
                ExtractionReport.Options.defaults()));
        assertEquals(json, ReportWriters.json(ExtractionReport.analyze(List.of(jar), "order",
                ExtractionReport.Options.defaults())));
        assertFalse(json.contains(temp.toString()), "report output names a local path");
    }

    @Test
    void ac_rep_17_blocker_evidence_roles_and_frozen_direction_survive_into_json_and_markdown() throws IOException {
        ExtractionReport report = ExtractionReport.analyze(List.of(fixture()), "order",
                ExtractionReport.Options.defaults());
        Map<String, Object> json = ExtractionReportWritersTest.parseJson(ReportWriters.json(report));
        assertEquals(report.findings().stream().map(ExtractionReportWritersTest::fields).toList(),
                json.get("findings"));
        assertEquals(json, ExtractionReportWritersTest.parseMarkdown(ReportWriters.markdown(report)));
        Map<Kind, Set<List<String>>> keys = new java.util.EnumMap<>(Kind.class);
        for (int i = 0; i < report.findings().size(); i++) {
            keys.computeIfAbsent(report.findings().get(i).kind(), kind -> new HashSet<>())
                    .add(List.copyOf(ExtractionReportWritersTest.evidence(json, i).keySet()));
        }
        assertEquals(Set.of(List.of("from", "to")), keys.get(Kind.FROZEN_NON_API_REFERENCE));
        assertEquals(Set.of(List.of("contract", "type", "member"), List.of("event", "type", "member")),
                keys.get(Kind.PROHIBITED_TYPE));
        assertEquals(Set.of(List.of("contract", "member")), keys.get(Kind.UNROUTABLE_CONTRACT));
        assertEquals(Set.of(List.of("table", "entity", "other-entity"), List.of("table", "entity", "migration")),
                keys.get(Kind.SHARED_TABLE));
        Set<Map<String, Object>> frozen = new HashSet<>();
        for (int i = 0; i < report.findings().size(); i++) {
            if (report.findings().get(i).kind() == Kind.FROZEN_NON_API_REFERENCE) {
                frozen.add(ExtractionReportWritersTest.evidence(json, i));
            }
        }
        assertEquals(Set.of(Map.of("from", ORDER + "Outbound", "to", PAYMENT + "Internal"),
                Map.of("from", PAYMENT + "Inbound", "to", ORDER + "Internal")), frozen);
    }
}
