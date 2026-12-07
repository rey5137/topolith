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
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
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
    private static final String REQUEST_MAPPING = "org.springframework.web.bind.annotation.RequestMapping";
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
                    // the controller maps the methods whose contract declarations carry no exchange (TL0044)
                    node.methods.stream().filter(method -> Set.of("missing", "good").contains(method.name))
                            .forEach(method -> method.visibleAnnotations = new ArrayList<>(List.of(
                                    annotation(REQUEST_MAPPING))));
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

    @Test
    void ac_topo_19_target_peer_placement_changes_boundary_blockers() throws IOException {
        Path host = fixture();
        Path topology = temp.resolve("topology.yml");
        Files.writeString(topology, """
                version: 1
                deployables:
                  colocated:
                    modules: {order: {mode: internal}, payment: {mode: internal}}
                  separated:
                    modules: {order: {mode: internal}}
                """);
        Path migration = host.resolve("db/modules/payment/V1__payment.sql");
        Files.createDirectories(migration.getParent());
        Files.writeString(migration, "CREATE TABLE shared_orders (id integer);");

        var options = ExtractionReport.Options.defaults();
        var colocated = ExtractionReport.analyze(List.of(host), "order", options,
                ExtractionReport.withTarget(topology, "colocated"));
        assertTrue(kind(colocated.findings(), Kind.FROZEN_NON_API_REFERENCE).isEmpty());
        var tables = kind(colocated.findings(), Kind.SHARED_TABLE);
        assertTrue(tables.stream().noneMatch(finding -> finding.evidence().containsKey("other-entity")));
        assertTrue(tables.stream()
                .noneMatch(finding -> finding.members().contains("db/modules/payment/V1__payment.sql")));
        assertTrue(tables.stream().anyMatch(finding -> finding.members().contains("db/shared/V1__shared.sql")));
        assertFalse(kind(colocated.findings(), Kind.PROHIBITED_TYPE).isEmpty());

        var separated = ExtractionReport.analyze(List.of(host), "order", options,
                ExtractionReport.withTarget(topology, "separated"));
        assertEquals(2, kind(separated.findings(), Kind.FROZEN_NON_API_REFERENCE).size());
        tables = kind(separated.findings(), Kind.SHARED_TABLE);
        assertTrue(tables.stream().anyMatch(finding -> finding.evidence().containsKey("other-entity")));
        assertTrue(tables.stream()
                .anyMatch(finding -> finding.members().contains("db/modules/payment/V1__payment.sql")));
        var legacy = ExtractionReport.analyze(List.of(host), "order", options);
        assertEquals(ReportWriters.json(legacy), ReportWriters.json(separated));
        assertEquals(ReportWriters.markdown(legacy), ReportWriters.markdown(separated));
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
        assertEquals(ExtractionReportWritersTest.withoutRecording(json),
                ExtractionReportWritersTest.parseMarkdown(ReportWriters.markdown(report)));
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

    private static final String GET = "org.springframework.web.service.annotation.GetExchange";
    private static final String STRING = "()Ljava/lang/String;";

    private static void provide(Path host, String... contracts) throws IOException {
        Path descriptor = host.resolve("META-INF/topolith/modules/order.properties");
        Files.writeString(descriptor, Files.readString(descriptor).replace("provides=",
                "provides=" + String.join(",", contracts) + ","));
    }

    /** A {@code package-info.class} of the order package carrying a class-retained {@code @TopolithModule}. */
    private static void declare(Path host, String id, String... listed) throws IOException {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V21, Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE | Opcodes.ACC_SYNTHETIC,
                "fixture/reportblockers/order/package-info", null, "java/lang/Object", null);
        AnnotationVisitor module = writer.visitAnnotation(
                "Lio/github/rey5137/topolith/annotation/TopolithModule;", false);
        module.visit("id", id);
        AnnotationVisitor provides = module.visitArray("provides");
        for (String name : listed) provides.visit(null, name);
        provides.visitEnd();
        module.visitEnd();
        writer.visitEnd();
        Files.write(host.resolve("fixture/reportblockers/order/package-info.class"), writer.toByteArray());
    }

    private void exchange(Path host, String type, String method) throws IOException {
        edit(host, type, node -> node.methods.stream().filter(value -> value.name.equals(method))
                .forEach(value -> value.visibleAnnotations = new ArrayList<>(List.of(annotation(GET)))));
    }

    private void handler(Path host, String type) throws IOException {
        edit(host, type, node -> node.visibleAnnotations = new ArrayList<>(List.of(
                annotation("org.springframework.web.bind.annotation.RestController"))));
    }

    private List<Finding> unroutable(Path host, String contract) throws IOException {
        return kind(analyze(host), Kind.UNROUTABLE_CONTRACT).stream()
                .filter(finding -> finding.evidence().get("contract").equals(ORDER_API + contract)).toList();
    }

    @Test
    void ac_rep_21_listed_contract_served_by_a_non_handler_bean_is_routable() throws IOException {
        Path host = fixture();
        provide(host, ORDER_API + "Listed");
        exchange(host, ORDER_API + "Listed", "listedGet");
        declare(host, "order", ORDER_API + "Listed");
        assertEquals(List.of(), unroutable(host, "Listed"));
        // as the runtime reads it, a declaration with another id lists nothing: the contract is inferred again
        declare(host, "payment", ORDER_API + "Listed");
        var inferred = unroutable(host, "Listed");
        assertEquals(1, inferred.size());
        assertEquals(Severity.BLOCKER, inferred.get(0).severity());
        assertEquals("no mapped module controller method (TL0044).", inferred.get(0).message());
    }

    @Test
    void ac_rep_21_listed_contract_method_without_its_own_exchange_is_tl0026_only() throws IOException {
        Path host = fixture();
        provide(host, ORDER_API + "Listed");
        declare(host, "order", ORDER_API + "Listed");
        // a type-level @HttpExchange does not map a listed method (D-125)
        edit(host, ORDER_API + "Listed", node -> node.visibleAnnotations = new ArrayList<>(List.of(
                annotation("org.springframework.web.service.annotation.HttpExchange"))));
        var findings = unroutable(host, "Listed");
        String member = ORDER_API + "Listed#listedGet" + STRING;
        assertEquals(List.of(key(Kind.UNROUTABLE_CONTRACT, evidence("contract", ORDER_API + "Listed",
                "member", member), List.of(ORDER_API + "Listed"), List.of(member))),
                findings.stream().map(ExtractionReportBlockersTest::key).toList());
        assertEquals(Severity.BLOCKER, findings.get(0).severity());
        assertTrue(findings.get(0).message().contains("TL0026"));
        assertFalse(findings.get(0).message().contains("TL0044"));
    }

    @Test
    void ac_rep_21_a_redeclared_method_needs_its_own_exchange() throws IOException {
        Path host = fixture();
        provide(host, ORDER_API + "Redeclared");
        edit(host, ORDER_API + "Redeclared", node -> node.methods.forEach(method -> method.visibleAnnotations = null));
        handler(host, ORDER + "RedeclaredController");
        String member = ORDER_API + "Redeclared#good" + STRING;
        declare(host, "order", ORDER_API + "Redeclared");
        var listed = unroutable(host, "Redeclared");
        assertEquals(1, listed.size());
        assertEquals(Severity.BLOCKER, listed.get(0).severity());
        assertEquals(List.of(member), listed.get(0).members());
        assertTrue(listed.get(0).message().contains("TL0026"));
        // inferred, Parent's annotated declaration makes the contract carry @HttpExchange: a partial-cover cost
        Files.delete(host.resolve("fixture/reportblockers/order/package-info.class"));
        var inferred = unroutable(host, "Redeclared");
        assertEquals(1, inferred.size());
        assertEquals(Severity.COST, inferred.get(0).severity());
        assertEquals(evidence("contract", ORDER_API + "Redeclared"), inferred.get(0).evidence());
        assertEquals(List.of(member), inferred.get(0).members());
    }

    private void map(Path host, String type, String method, String annotation) throws IOException {
        edit(host, type, node -> node.methods.stream().filter(value -> value.name.equals(method))
                .forEach(value -> value.visibleAnnotations = new ArrayList<>(List.of(annotation(annotation)))));
    }

    private List<Finding> of(List<Finding> findings, Severity severity) {
        return findings.stream().filter(finding -> finding.severity() == severity).toList();
    }

    @Test
    void ac_rep_21_separate_http_interface_is_one_cost_per_contract_and_interface() throws IOException {
        Path host = fixture();
        provide(host, ORDER_API + "Separate");
        handler(host, ORDER + "SeparateController");
        map(host, ORDER + "SeparateController", "separate", REQUEST_MAPPING);
        map(host, ORDER + "SeparateController", "other", REQUEST_MAPPING);
        edit(host, ORDER + "HttpSeparate", node -> node.visibleAnnotations = new ArrayList<>(List.of(
                annotation("org.springframework.web.service.annotation.HttpExchange"))));
        var findings = unroutable(host, "Separate");
        assertEquals(1, findings.size());
        Finding cost = findings.get(0);
        assertEquals(Severity.COST, cost.severity());
        assertEquals(evidence("contract", ORDER_API + "Separate", "http-interface", ORDER + "HttpSeparate"),
                cost.evidence());
        assertEquals(List.of(ORDER_API + "Separate", ORDER + "HttpSeparate"), cost.classes());
        assertEquals(List.of(ORDER_API + "Separate#separate" + STRING, ORDER_API + "Separate#other" + STRING),
                cost.members());
        assertTrue(cost.fix().contains("topolith.modules.order.remote.http-interface." + ORDER_API + "Separate="
                + ORDER + "HttpSeparate"));
        // without @HttpExchange on the HTTP interface, the TL0026 client check fails; its fix names both ways out
        edit(host, ORDER + "HttpSeparate", node -> node.visibleAnnotations = null);
        var blockers = unroutable(host, "Separate");
        assertEquals(2, blockers.size());
        for (Finding blocker : blockers) {
            assertEquals(Severity.BLOCKER, blocker.severity());
            assertTrue(blocker.message().contains("TL0026") && !blocker.message().contains("TL0044"));
            assertTrue(blocker.fix().contains("@HttpExchange")
                    && blocker.fix().contains("topolith.modules.order.remote.http-interface." + ORDER_API
                            + "Separate (D-49)"));
        }
    }

    @Test
    void ac_rep_21_a_type_level_only_http_interface_leaves_its_methods_unmapped_tl0044() throws IOException {
        Path host = fixture();
        provide(host, ORDER_API + "Separate");
        handler(host, ORDER + "SeparateController");
        edit(host, ORDER + "HttpSeparate", node -> node.visibleAnnotations = new ArrayList<>(List.of(
                annotation("org.springframework.web.service.annotation.HttpExchange"))));
        var findings = unroutable(host, "Separate");
        // the runtime registers no route for a method without its own mapping: one TL0044 blocker per method
        var blockers = of(findings, Severity.BLOCKER);
        assertEquals(Set.of(ORDER_API + "Separate#separate" + STRING, ORDER_API + "Separate#other" + STRING),
                blockers.stream().flatMap(finding -> finding.members().stream()).collect(Collectors.toSet()));
        assertEquals(2, blockers.size());
        for (Finding blocker : blockers) {
            assertEquals("no mapped module controller method (TL0044).", blocker.message());
        }
        // the D-49 cost stays beside them
        assertEquals(1, of(findings, Severity.COST).size());
        assertEquals(ORDER + "HttpSeparate", of(findings, Severity.COST).get(0).evidence().get("http-interface"));
        // mapping both methods leaves the cost alone
        map(host, ORDER + "SeparateController", "separate", REQUEST_MAPPING);
        map(host, ORDER + "SeparateController", "other", REQUEST_MAPPING);
        assertEquals(List.of(Severity.COST), unroutable(host, "Separate").stream().map(Finding::severity).toList());
    }

    @Test
    void ac_rep_21_an_unmapped_controller_method_is_tl0044_and_a_mapped_one_is_a_cost_only() throws IOException {
        Path host = fixture();
        provide(host, ORDER_API + "Partial");
        exchange(host, ORDER_API + "Partial", "annotated");
        handler(host, ORDER + "PartialController");
        var findings = unroutable(host, "Partial");
        String member = ORDER_API + "Partial#plain" + STRING;
        // A: plain() has no mapping anywhere, so the runtime's route coverage fails it
        assertEquals(List.of(key(Kind.UNROUTABLE_CONTRACT,
                evidence("contract", ORDER_API + "Partial", "member", member),
                List.of(ORDER_API + "Partial"), List.of(member))),
                findings.stream().map(ExtractionReportBlockersTest::key).toList());
        assertEquals(Severity.BLOCKER, findings.get(0).severity());
        assertEquals("no mapped module controller method (TL0044).", findings.get(0).message());
        // D: a @RequestMapping-family annotation on the concrete method leaves the client-side cost only
        map(host, ORDER + "PartialController", "plain", REQUEST_MAPPING);
        findings = unroutable(host, "Partial");
        assertEquals(List.of(key(Kind.UNROUTABLE_CONTRACT, evidence("contract", ORDER_API + "Partial"),
                List.of(ORDER_API + "Partial"), List.of(member))),
                findings.stream().map(ExtractionReportBlockersTest::key).toList());
        assertEquals(Severity.COST, findings.get(0).severity());
        assertTrue(findings.get(0).message().contains("when a module controller maps the method itself"));
    }

    @Test
    void ac_rep_21_a_mapping_meta_annotation_on_the_concrete_method_counts() throws IOException {
        Path host = fixture();
        provide(host, ORDER_API + "Partial");
        exchange(host, ORDER_API + "Partial", "annotated");
        handler(host, ORDER + "PartialController");
        edit(host, ORDER + "InvisibleExchange", node -> node.visibleAnnotations = new ArrayList<>(List.of(
                annotation(REQUEST_MAPPING))));
        map(host, ORDER + "PartialController", "plain", ORDER + "InvisibleExchange");
        assertEquals(List.of(Severity.COST), unroutable(host, "Partial").stream().map(Finding::severity).toList());
    }

    @Test
    void ac_rep_21_an_exchange_on_an_interface_declaration_serves_a_plain_concrete_method() throws IOException {
        Path host = fixture();
        provide(host, ORDER_API + "Partial");
        exchange(host, ORDER_API + "Partial", "annotated");
        exchange(host, ORDER_API + "Partial", "plain");
        handler(host, ORDER + "PartialController");
        // E: the runtime's handler mapping finds @HttpExchange on the interface method; both are annotated and served
        assertEquals(List.of(), unroutable(host, "Partial"));
        // a @RequestMapping on the interface declaration maps the method too; the contract still lacks an exchange
        edit(host, ORDER_API + "Partial", node -> node.methods.stream().filter(method -> method.name.equals("plain"))
                .forEach(method -> method.visibleAnnotations = new ArrayList<>(List.of(annotation(REQUEST_MAPPING)))));
        assertEquals(List.of(Severity.COST), unroutable(host, "Partial").stream().map(Finding::severity).toList());
    }

    @Test
    void ac_rep_21_an_unannotated_and_unmapped_method_is_one_blocker_with_both_reasons() throws IOException {
        Path host = fixture();
        provide(host, ORDER_API + "Partial");
        handler(host, ORDER + "PartialController");
        var findings = unroutable(host, "Partial");
        assertEquals(2, findings.size());
        for (Finding finding : findings) {
            assertEquals(Severity.BLOCKER, finding.severity());
            assertEquals("no @HttpExchange-family annotation on the contract or an interface extending it (TL0026); "
                    + "no mapped module controller method (TL0044).", finding.message());
            assertTrue(finding.fix().endsWith("implement and map the method in a module controller."));
        }
    }

    private void table(Path host, String entity, String... values) throws IOException {
        edit(host, entity, node -> node.visibleAnnotations.stream()
                .filter(annotation -> annotation.desc.equals("Ljakarta/persistence/Table;"))
                .forEach(annotation -> annotation.values = new ArrayList<>(List.of(values))));
    }

    private Map<String, Severity> shared(List<Finding> findings, String entity) {
        Map<String, Severity> result = new java.util.TreeMap<>();
        kind(findings, Kind.SHARED_TABLE).stream().filter(finding -> finding.evidence().get("entity").equals(entity))
                .forEach(finding -> result.put(finding.evidence().getOrDefault("other-entity",
                        finding.evidence().get("migration")) + " " + finding.evidence().get("table"),
                        finding.severity()));
        return result;
    }

    @Test
    void ac_rep_09_entity_tables_compare_catalog_and_schema() throws IOException {
        Path host = fixture();
        table(host, ORDER + "SharedEntity", "name", "shared_orders", "schema", "ord");
        table(host, PAYMENT + "SharedEntity", "name", "shared_orders", "schema", "pay");
        // different schemas: no entity match; unqualified outside migrations become possible matches
        assertEquals(Map.of("db/shared/V1__shared.sql ord.shared_orders", Severity.COST,
                        "db/shared/changelog.json ord.shared_orders", Severity.COST),
                shared(analyze(host), ORDER + "SharedEntity"));
        table(host, PAYMENT + "SharedEntity", "name", "shared_orders", "schema", "ord");
        assertEquals(Severity.BLOCKER, shared(analyze(host), ORDER + "SharedEntity")
                .get(PAYMENT + "SharedEntity ord.shared_orders"));
        table(host, PAYMENT + "SharedEntity", "name", "shared_orders");
        assertEquals(Severity.COST, shared(analyze(host), ORDER + "SharedEntity")
                .get(PAYMENT + "SharedEntity ord.shared_orders"));
        table(host, ORDER + "SharedEntity", "name", "shared_orders", "catalog", "one", "schema", "ord");
        table(host, PAYMENT + "SharedEntity", "name", "shared_orders", "catalog", "two", "schema", "ord");
        assertTrue(shared(analyze(host), ORDER + "SharedEntity").keySet().stream()
                .noneMatch(key -> key.startsWith(PAYMENT)));
    }

    @Test
    void ac_rep_09_migration_tables_compare_catalog_and_schema() throws IOException {
        Path host = fixture();
        table(host, ORDER + "PrivateEntity", "name", "private_orders", "schema", "ord");
        Files.writeString(host.resolve("db/shared/V2__qualified.sql"), """
                ALTER TABLE private_orders ADD COLUMN state integer;
                CREATE TABLE ord.private_orders (id bigint);
                CREATE TABLE ord.own_orders (id bigint);
                """);
        Files.writeString(host.resolve("db/shared/qualified.xml"), """
                <databaseChangeLog><changeSet id="q" author="example">
                  <createTable schemaName="pay" tableName="private_orders"/>
                </changeSet></databaseChangeLog>
                """);
        Files.writeString(host.resolve("db/shared/qualified.yaml"), """
                databaseChangeLog:
                  - changeSet:
                      changes:
                        - createTable:
                            tableName: private_orders
                """);
        List<Finding> findings = analyze(host);
        // an exact qualified match wins over the same script's unqualified one; another schema is no match
        assertEquals(Map.of("db/shared/V2__qualified.sql ord.private_orders", Severity.BLOCKER,
                        "db/shared/qualified.yaml ord.private_orders", Severity.COST),
                shared(findings, ORDER + "PrivateEntity"));
        assertEquals(Map.of("db/shared/V2__qualified.sql own_orders", Severity.COST),
                shared(findings, ORDER + "OwnEntity"));
    }

    private Finding sharedFinding(List<Finding> findings, String entity, String other) {
        return kind(findings, Kind.SHARED_TABLE).stream().filter(finding -> finding.evidence().get("entity")
                .equals(entity) && other.equals(finding.evidence().getOrDefault("other-entity",
                finding.evidence().get("migration")))).findFirst().orElse(null);
    }

    @Test
    void ac_rep_09_a_placeholder_catalog_or_schema_is_unknown_and_named_in_a_cost() throws IOException {
        Path host = fixture();
        // different: a literal schema against a Liquibase placeholder is no longer a clean mismatch
        table(host, ORDER + "PrivateEntity", "name", "private_orders", "schema", "app");
        Files.writeString(host.resolve("db/shared/placeholder.xml"), """
                <databaseChangeLog><changeSet id="p" author="example">
                  <addColumn schemaName="${app.schema}" tableName="private_orders"/>
                </changeSet></databaseChangeLog>
                """);
        Finding migration = sharedFinding(analyze(host), ORDER + "PrivateEntity", "db/shared/placeholder.xml");
        assertEquals(Severity.COST, migration.severity());
        assertTrue(migration.message().contains("the placeholder '${app.schema}' is not resolved"));
        // a literal schema that differs from another literal one is still no match
        Files.writeString(host.resolve("db/shared/placeholder.xml"), """
                <databaseChangeLog><changeSet id="p" author="example">
                  <addColumn schemaName="other" tableName="private_orders"/>
                </changeSet></databaseChangeLog>
                """);
        assertEquals(null, sharedFinding(analyze(host), ORDER + "PrivateEntity", "db/shared/placeholder.xml"));
        // same: equal placeholders on both entities are still unknown, so a cost and not a blocker
        table(host, ORDER + "SharedEntity", "name", "shared_orders", "schema", "${app.schema}");
        table(host, PAYMENT + "SharedEntity", "name", "shared_orders", "schema", "${app.schema}");
        Finding same = sharedFinding(analyze(host), ORDER + "SharedEntity", PAYMENT + "SharedEntity");
        assertEquals(Severity.COST, same.severity());
        assertTrue(same.message().contains("the placeholder '${app.schema}' is not resolved"));
        // against an empty side: the cost names the placeholder rather than the default schema
        table(host, PAYMENT + "SharedEntity", "name", "shared_orders");
        Finding empty = sharedFinding(analyze(host), ORDER + "SharedEntity", PAYMENT + "SharedEntity");
        assertEquals(Severity.COST, empty.severity());
        assertTrue(empty.message().contains("the placeholder '${app.schema}' is not resolved"));
        assertFalse(empty.message().contains("default catalog"));
        // a placeholder catalog is unknown the same way
        table(host, ORDER + "SharedEntity", "name", "shared_orders", "catalog", "${db}");
        table(host, PAYMENT + "SharedEntity", "name", "shared_orders", "catalog", "main");
        Finding catalog = sharedFinding(analyze(host), ORDER + "SharedEntity", PAYMENT + "SharedEntity");
        assertEquals(Severity.COST, catalog.severity());
        assertTrue(catalog.message().contains("the placeholder '${db}' is not resolved"));
    }

    @Test
    void ac_rep_09_split_package_info_declarations_are_unioned_as_the_runtime_lists_them() throws IOException {
        Path host = fixture();
        provide(host, ORDER_API + "Listed");
        // a second jar carries the declaration that lists the contract; the first lists none
        Path second = temp.resolve("second");
        Files.createDirectories(second.resolve("fixture/reportblockers/order"));
        declare(host, "order");
        declare(second, "order", ORDER_API + "Listed");
        Path jar = temp.resolve("split.jar");
        try (var out = new java.util.jar.JarOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new java.util.zip.ZipEntry("fixture/reportblockers/order/package-info.class"));
            out.write(Files.readAllBytes(second.resolve("fixture/reportblockers/order/package-info.class")));
            out.closeEntry();
        }
        // only the first package-info is seen: inferred, so the missing exchange and controller are TL0026 + TL0044
        assertEquals(1, unroutable(host, "Listed").size());
        assertTrue(unroutable(host, "Listed").get(0).message().contains("TL0044"));
        var listed = ExtractionReport.analyze(List.of(host, jar), "order", ExtractionReport.Options.defaults())
                .findings().stream().filter(finding -> finding.kind() == Kind.UNROUTABLE_CONTRACT
                        && ORDER_API.concat("Listed").equals(finding.evidence().get("contract"))).toList();
        // listed through the second package-info: the route is registered (D-125), so only TL0026 can remain
        assertEquals(1, listed.size());
        assertEquals("listed contract method has no @HttpExchange-family annotation (TL0026).",
                listed.get(0).message());
    }

    @Test
    void ac_rep_07_a_listened_event_no_descriptor_publishes_is_not_checked() throws IOException {
        Path host = fixture();
        Path order = host.resolve("META-INF/topolith/modules/order.properties");
        Files.writeString(order, Files.readString(order).replace("listens=", "listens=" + PAYMENT_API
                + "UnpublishedEvent,"));
        assertTrue(kind(analyze(host), Kind.PROHIBITED_TYPE).stream()
                .noneMatch(finding -> finding.classes().contains(PAYMENT_API + "UnpublishedEvent")));
        Path payment = host.resolve("META-INF/topolith/modules/payment.properties");
        Files.writeString(payment, Files.readString(payment).replace("publishes=", "publishes=" + PAYMENT_API
                + "UnpublishedEvent,"));
        assertTrue(kind(analyze(host), Kind.PROHIBITED_TYPE).stream().map(ExtractionReportBlockersTest::key)
                .anyMatch(prohibited(PAYMENT_API + "UnpublishedEvent", "java.io.InputStream",
                        PAYMENT_API + "UnpublishedEvent#stream")::equals));
    }
}
