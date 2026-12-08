package io.github.rey5137.topolith.tooling;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import io.github.rey5137.topolith.tooling.ExtractionReport.Finding;
import io.github.rey5137.topolith.tooling.ExtractionReport.Kind;
import io.github.rey5137.topolith.tooling.ExtractionReport.Severity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;

import static org.junit.jupiter.api.Assertions.*;

class ExtractionReportCostsTest {
    private static final String ROOT = "fixture.reportcosts.";
    private static final String CALLER = ROOT + "order.Calls";
    private static final String PAYMENT = ROOT + "payment.api.PaymentContract";
    private static final String ORDER = ROOT + "order.api.OrderContract";
    @TempDir Path temp;

    private ExtractionReport fixture() throws IOException {
        return fixture(List.of());
    }

    private ExtractionReport fixture(List<String> infrastructure) throws IOException {
        return fixture(infrastructure, Map.of());
    }

    private ExtractionReport fixture(List<String> infrastructure, Map<String, String> resources) throws IOException {
        return fixture(infrastructure, resources, false);
    }

    private ExtractionReport fixture(List<String> infrastructure, Map<String, String> resources, boolean review)
            throws IOException {
        Path output = temp.resolve("host");
        Path config = temp.resolve("config");
        copy(Path.of("src/test/resources/cost-fixture"), output);
        copy(Path.of("src/test/resources/cost-config"), config);
        copy(Path.of("target/test-classes/fixture/reportcosts"), output.resolve("fixture/reportcosts"));
        if (!review) {
            try (var paths = Files.walk(output.resolve("fixture/reportcosts/order/review"))) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
        try (var paths = Files.walk(output.resolve("fixture"))) {
            for (Path path : paths.filter(file -> file.toString().endsWith(".class")).toList()) {
                ClassNode node = new ClassNode();
                new ClassReader(Files.readAllBytes(path)).accept(node, 0);
                if (node.name.endsWith("/Handler")) {
                    node.visibleAnnotations = new ArrayList<>(List.of(
                            annotation("org.springframework.web.bind.annotation.RestController")));
                }
                if (node.name.endsWith("Contract")) {
                    for (var method : node.methods) {
                        method.visibleAnnotations = new ArrayList<>(List.of(
                                annotation("org.springframework.web.service.annotation.HttpExchange")));
                    }
                }
                if (node.name.endsWith("/TransactionalCaller")) {
                    String type = node.name.contains("/order/") ? "org.springframework.transaction.annotation"
                            : "jakarta.transaction";
                    node.invisibleAnnotations = new ArrayList<>(List.of(annotation(type + ".Transactional")));
                }
                for (var method : node.methods) {
                    if (Set.of("txSpring", "txLambda", "txInbound").contains(method.name)) {
                        method.visibleAnnotations = new ArrayList<>(List.of(
                                annotation("org.springframework.transaction.annotation.Transactional")));
                    } else if (method.name.equals("txJakarta")) {
                        method.invisibleAnnotations = new ArrayList<>(List.of(
                                annotation("jakarta.transaction.Transactional")));
                    }
                }
                if (node.name.endsWith("/Routes")) {
                    node.visibleAnnotations = new ArrayList<>(List.of(
                            annotation("org.springframework.stereotype.Controller"),
                            strings("org.springframework.web.bind.annotation.RequestMapping", "path", "/orders")));
                    for (var method : node.methods) {
                        if (method.name.startsWith("<")) continue;
                        method.visibleAnnotations = new ArrayList<>(List.of(
                                strings("io.github.rey5137.topolith.contract.Audience", "value",
                                        method.name.equals("list") ? "public" : "admin"),
                                strings("org.springframework.web.bind.annotation.GetMapping", "path",
                                        method.name.equals("list") ? "/list" : "/admin")));
                    }
                }
                if (node.name.contains("/review/")) {
                    String tx = node.name.contains("Jakarta") ? "jakarta.transaction.Transactional"
                            : "org.springframework.transaction.annotation.Transactional";
                    if (node.name.endsWith("Base") || node.name.endsWith("TypeInterface")) {
                        node.visibleAnnotations = new ArrayList<>(List.of(annotation(tx)));
                    }
                    if (node.name.endsWith("MethodInterface") || node.name.endsWith("MethodParent")) {
                        node.methods.stream().filter(method -> method.name.equals("call")).forEach(method ->
                                method.visibleAnnotations = new ArrayList<>(List.of(annotation(tx))));
                    }
                    if (node.name.endsWith("ReviewCalls")) {
                        node.methods.stream().filter(method -> method.name.equals("staticHelper")).forEach(method ->
                                method.visibleAnnotations = new ArrayList<>(List.of(annotation(tx))));
                    }
                    if (node.name.endsWith("ReviewRoutes")) {
                        node.visibleAnnotations = new ArrayList<>(List.of(
                                annotation("org.springframework.stereotype.Controller")));
                        for (var method : node.methods) {
                            if (method.name.startsWith("<")) continue;
                            method.visibleAnnotations = new ArrayList<>(List.of(
                                    strings("io.github.rey5137.topolith.contract.Audience", "value", "public"),
                                    strings("org.springframework.web.bind.annotation.GetMapping", "path",
                                            method.name.equals("empty") ? "" : "/")));
                        }
                    }
                }
                ClassWriter writer = new ClassWriter(0);
                node.accept(writer);
                Files.write(path, writer.toByteArray());
            }
        }
        for (String name : infrastructure) {
            ClassWriter writer = new ClassWriter(0);
            writer.visit(61, org.objectweb.asm.Opcodes.ACC_PUBLIC, name.replace('.', '/'),
                    null, "java/lang/Object", null);
            writer.visitEnd();
            Path path = output.resolve(name.replace('.', '/') + ".class");
            Files.createDirectories(path.getParent());
            Files.write(path, writer.toByteArray());
        }
        for (var entry : resources.entrySet()) {
            Path root = entry.getKey().startsWith("application.") ? config : output;
            Files.writeString(root.resolve(entry.getKey()), entry.getValue());
        }
        return ExtractionReport.analyze(List.of(output, config), "order", ExtractionReport.Options.defaults());
    }

    private static AnnotationNode strings(String type, String key, String value) {
        AnnotationNode annotation = annotation(type);
        annotation.values = new ArrayList<>(List.of(key, List.of(value)));
        return annotation;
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

    private static List<Finding> kind(ExtractionReport report, Kind kind) {
        return report.findings().stream().filter(finding -> finding.kind() == kind).toList();
    }

    private static String source(Finding finding) {
        String member = finding.members().getFirst();
        return member.substring(0, member.indexOf('('));
    }

    @Test
    void ac_rep_12_callback_provenance_survives_conditional_frames() throws IOException {
        var findings = kind(fixture(List.of(), Map.of(), true), Kind.CALL_IN_LOOP);
        for (var entry : Map.of("collect", 1L, "conditionalCallback", 2L,
                "switchCallback", 3L, "tableCallback", 4L).entrySet()) {
            assertEquals(entry.getValue(), findings.stream().filter(finding -> source(finding)
                    .equals(ROOT + "order.review.ReviewCalls#" + entry.getKey())).count(), entry.getKey());
        }
        assertTrue(findings.stream().noneMatch(finding -> source(finding)
                .equals(ROOT + "order.review.ReviewCalls#stored")));
    }

    @Test
    void ac_rep_11_transactions_resolve_superclasses_and_interfaces() throws IOException {
        var findings = kind(fixture(List.of(), Map.of(), true), Kind.TRANSACTIONAL_BOUNDARY);
        for (String type : List.of("SpringChild", "JakartaChild", "SpringTypeCaller", "JakartaTypeCaller",
                "SpringMethodCaller", "JakartaMethodCaller", "SpringMethodChild", "JakartaMethodChild",
                "SpringParentChild", "JakartaParentChild")) {
            assertTrue(findings.stream().anyMatch(finding -> source(finding)
                    .equals(ROOT + "order.review.ReviewCalls$" + type + "#call")), type);
        }
    }

    @Test
    void ac_rep_10_static_contract_helpers_have_no_remote_transaction_or_loop_cost() throws IOException {
        var report = fixture(List.of(), Map.of(), true);
        for (Kind kind : List.of(Kind.REMOTE_CALL_SITE, Kind.TRANSACTIONAL_BOUNDARY, Kind.CALL_IN_LOOP)) {
            assertTrue(kind(report, kind).stream().flatMap(finding -> finding.members().stream())
                    .noneMatch(member -> member.contains("ReviewCalls#staticHelper(")), kind.toString());
        }
    }

    @Test
    void ac_rep_15_empty_and_slash_handler_paths_match_gateway_routes() throws IOException {
        var findings = kind(fixture(List.of(), Map.of(), true), Kind.AUDIENCE_ROUTE);
        for (String name : List.of("empty", "slash")) {
            var finding = findings.stream().filter(item -> source(item)
                    .equals(ROOT + "order.review.ReviewRoutes#" + name)).findFirst().orElseThrow();
            assertEquals("Audience routes /api/order" + (name.equals("empty") ? "" : "/")
                    + ": gateway target moves to the extracted process.", finding.message());
        }
    }

    @Test
    void ac_rep_10_counts_call_sites_in_both_directions_including_host_and_method_references() throws IOException {
        var findings = kind(fixture(), Kind.REMOTE_CALL_SITE);
        assertEquals(4, findings.size());
        Map<String, Finding> callers = findings.stream().collect(Collectors.toMap(
                finding -> finding.classes().stream().filter(name -> !name.endsWith("Contract")).findFirst()
                        .orElseThrow(), Function.identity()));
        assertEquals(Set.of(CALLER, ROOT + "Host", ROOT + "order.TransactionalCaller",
                ROOT + "payment.TransactionalCaller"), callers.keySet());
        assertTrue(callers.get(CALLER).message().startsWith("30 call sites"));
        assertEquals(Map.of("caller", CALLER, "callee", PAYMENT, "count", "30"), callers.get(CALLER).evidence());
        assertEquals(Map.of("caller", ROOT + "Host", "callee", ORDER, "count", "3"),
                callers.get(ROOT + "Host").evidence());
        for (Finding finding : findings) {
            assertEquals(List.of("caller", "callee", "count"), List.copyOf(finding.evidence().keySet()));
            assertEquals(List.of(finding.evidence().get("caller"), finding.evidence().get("callee")),
                    finding.classes());
        }
        assertTrue(callers.get(CALLER).classes().contains(PAYMENT));
        assertEquals(27, callers.get(CALLER).members().size());
        assertTrue(callers.get(ROOT + "Host").message().startsWith("3 call sites"));
        assertTrue(callers.get(ROOT + "Host").classes().contains(ORDER));
        for (String module : List.of("order", "payment")) {
            assertTrue(callers.get(ROOT + module + ".TransactionalCaller").message().startsWith("1 call sites"));
        }
        assertTrue(findings.stream().allMatch(finding -> finding.severity() == Severity.COST));
        assertTrue(findings.stream().flatMap(finding -> finding.members().stream())
                .noneMatch(member -> member.contains("lambda$")));
    }

    @Test
    void ac_topo_19_colocated_peers_lose_remote_costs_but_host_calls_still_cross() throws IOException {
        fixture();
        Path topology = temp.resolve("topology.yml");
        Files.writeString(topology, """
                version: 1
                deployables:
                  together:
                    modules: {order: {mode: internal}, payment: {mode: internal}}
                  separate:
                    modules: {order: {mode: internal}, payment: {mode: external, remote: {service-id: payments}}}
                """);
        var options = ExtractionReport.Options.defaults();
        var classPath = List.of(temp.resolve("host"));
        var colocated = ExtractionReport.analyze(classPath, "order", options,
                ExtractionReport.withTarget(topology, "together"));
        assertEquals(List.of(ROOT + "Host"), kind(colocated, Kind.REMOTE_CALL_SITE).stream()
                .map(finding -> finding.evidence().get("caller")).toList());
        assertTrue(kind(colocated, Kind.EVENT_BOUNDARY).isEmpty());
        assertFalse(kind(colocated, Kind.REQUIRED_PEER).isEmpty());
        var separated = ExtractionReport.analyze(classPath, "order", options,
                ExtractionReport.withTarget(topology, "separate"));
        assertEquals(4, kind(separated, Kind.REMOTE_CALL_SITE).size());
        assertEquals(2, kind(separated, Kind.EVENT_BOUNDARY).size());
    }

    @Test
    void ac_rep_11_method_and_class_transactions_in_both_directions_need_compensation() throws IOException {
        var findings = kind(fixture(), Kind.TRANSACTIONAL_BOUNDARY);
        assertEquals(Set.of(CALLER + "#txSpring", CALLER + "#txJakarta", CALLER + "#txLambda",
                ROOT + "Host#txInbound", ROOT + "order.TransactionalCaller#call",
                ROOT + "payment.TransactionalCaller#call"),
                findings.stream().map(ExtractionReportCostsTest::source).collect(Collectors.toSet()));
        assertEquals(6, findings.size());
        for (Finding finding : findings) {
            assertEquals(List.of("caller", "member", "count"), List.copyOf(finding.evidence().keySet()));
            assertEquals(finding.classes().getFirst(), finding.evidence().get("caller"));
            assertEquals(finding.members().getFirst(), finding.evidence().get("member"));
            assertTrue(Integer.parseInt(finding.evidence().get("count")) >= 1);
        }
        Finding single = findings.stream()
                .filter(finding -> source(finding).equals(ROOT + "order.TransactionalCaller#call"))
                .findFirst().orElseThrow();
        assertEquals(Map.of("caller", ROOT + "order.TransactionalCaller", "member", single.members().getFirst(),
                "count", "1"), single.evidence());
        assertTrue(findings.stream().allMatch(finding -> finding.severity() == Severity.COST
                && finding.fix().contains("compensation") && finding.fix().contains("cannot roll back the callee")));
    }

    @Test
    void ac_rep_12_each_loop_branch_and_jdk_iteration_case_has_per_site_evidence() throws IOException {
        var findings = kind(fixture(), Kind.CALL_IN_LOOP);
        Set<String> methods = Set.of("forLoop", "whileLoop", "lambdaInLoop", "nestedLambda", "referenceInLoop",
                "iterableLambda", "iterableReference", "concrete", "inherited", "overridden", "mapLambda",
                "mapReference", "iteratorLambda", "iteratorReference", "streamLambda", "streamReference",
                "nestedIteration");
        assertEquals(methods.stream().map(name -> CALLER + "#" + name).collect(Collectors.toSet()),
                findings.stream().map(ExtractionReportCostsTest::source).collect(Collectors.toSet()));
        assertEquals(18, findings.size());
        assertEquals(2, findings.stream().filter(finding -> source(finding).equals(CALLER + "#forLoop")).count());
        for (var finding : findings) {
            assertEquals(Severity.COST, finding.severity());
            assertEquals(List.of(CALLER, PAYMENT), finding.classes());
            assertEquals(List.of("caller", "callee", "member"), List.copyOf(finding.evidence().keySet()));
            assertEquals(Map.of("caller", CALLER, "callee", PAYMENT, "member", finding.members().getFirst()),
                    finding.evidence());
            assertTrue(finding.message().contains("instruction "));
            String name = source(finding).substring(CALLER.length() + 1);
            String reason = switch (name) {
                case "forLoop", "whileLoop", "referenceInLoop" -> "backward branch";
                case "lambdaInLoop", "nestedLambda" -> "lambda created inside a backward branch";
                default -> "JDK iteration";
            };
            assertTrue(finding.message().contains(reason), finding::toString);
        }
    }

    @Test
    void ac_rep_12_plain_calls_and_unlisted_higher_order_calls_are_not_loop_findings() throws IOException {
        var report = fixture();
        Set<String> excluded = Set.of("plain", "reference", "txSpring", "txJakarta", "txLambda",
                "higherOrderLambda", "higherOrderReference", "storedCallback", "lookalike");
        var remote = kind(report, Kind.REMOTE_CALL_SITE).stream()
                .filter(finding -> finding.classes().contains(CALLER)).findFirst().orElseThrow();
        for (String name : excluded) {
            assertTrue(remote.members().stream().anyMatch(member -> member.startsWith(CALLER + "#" + name + "(")));
            assertTrue(kind(report, Kind.CALL_IN_LOOP).stream()
                    .noneMatch(finding -> source(finding).equals(CALLER + "#" + name)));
        }
    }

    @Test
    void ac_rep_19_cost_fixture_adds_no_blockers() throws IOException {
        assertTrue(fixture().findings().stream().noneMatch(finding -> finding.severity() == Severity.BLOCKER));
    }
    @Test
    void ac_rep_13_events_cross_in_both_directions_without_infrastructure() throws IOException {
        List<Finding> events = kind(fixture(), Kind.EVENT_BOUNDARY);
        assertEquals(2, events.size());
        assertEquals(Set.of(ROOT + "order.api.OrderEvent", ROOT + "payment.api.PaymentEvent"), events.stream()
                .flatMap(finding -> finding.classes().stream()).collect(Collectors.toSet()));
        assertTrue(events.stream().anyMatch(finding -> finding.message().contains("outbound from order")));
        assertTrue(events.stream().anyMatch(finding -> finding.message().contains("inbound to order")));
        assertEquals(Set.of(Map.of("event", ROOT + "order.api.OrderEvent", "direction", "outbound", "count", "1"),
                Map.of("event", ROOT + "payment.api.PaymentEvent", "direction", "inbound", "count", "1")),
                events.stream().map(Finding::evidence).collect(Collectors.toSet()));
        for (Finding event : events) {
            assertEquals(List.of("event", "direction", "count"), List.copyOf(event.evidence().keySet()));
            assertEquals(2, event.members().size());
            assertTrue(event.message().contains("Transports: none found; persistent registry: none found"));
        }
    }

    @Test
    void ac_rep_13_names_every_host_transport_and_persistent_registry_by_class_presence() throws IOException {
        List<Finding> events = kind(fixture(List.of(
                "io.github.rey5137.topolith.events.TopolithKafkaAutoConfiguration$KafkaTransport",
                "io.github.rey5137.topolith.events.TopolithAmqpAutoConfiguration$AmqpTransport",
                "io.github.rey5137.topolith.spring.cloud.TopolithStreamAutoConfiguration$StreamTransport",
                "org.springframework.modulith.events.jdbc.JdbcEventPublicationRepository",
                "org.springframework.modulith.events.jpa.JpaEventPublicationRepository",
                "org.springframework.modulith.events.mongodb.MongoDbEventPublicationRepository")), Kind.EVENT_BOUNDARY);
        assertEquals(2, events.size());
        assertTrue(events.stream().allMatch(finding -> finding.message().contains(
                "Transports: AMQP, Cloud Stream, Kafka; persistent registry: JDBC, JPA, MongoDB")));
    }

    @Test
    void ac_rep_14_required_peers_are_info() throws IOException {
        List<Finding> peers = kind(fixture(), Kind.REQUIRED_PEER);
        assertEquals(1, peers.size());
        assertEquals(Severity.INFO, peers.getFirst().severity());
        assertEquals(List.of("order requires payment"), peers.getFirst().members());
        assertEquals(Map.of("peer", "payment"), peers.getFirst().evidence());
        assertTrue(peers.getFirst().message().contains("Required peer payment"));
    }

    @Test
    void ac_rep_15_audience_gateway_targets_move_with_resolved_or_unresolved_routes() throws IOException {
        List<Finding> routes = kind(fixture(), Kind.AUDIENCE_ROUTE);
        assertEquals(2, routes.size());
        Finding resolved = routes.stream().filter(finding -> source(finding).endsWith("#list"))
                .findFirst().orElseThrow();
        Finding unresolved = routes.stream().filter(finding -> source(finding).endsWith("#unresolved"))
                .findFirst().orElseThrow();
        assertEquals(Severity.INFO, resolved.severity());
        assertTrue(resolved.message().contains("/api/order/orders/list"));
        assertTrue(unresolved.message().contains("admin (route unresolved"));
        for (Finding route : routes) assertEquals(Map.of("member", route.members().getFirst()), route.evidence());
        assertTrue(routes.stream().allMatch(finding -> finding.message()
                .contains("gateway target moves to the extracted process")));
    }

    @Test
    void ac_rep_17_all_new_kinds_have_complete_evidence_and_guidance() throws IOException {
        Set<Kind> kinds = Set.of(Kind.REMOTE_CALL_SITE, Kind.TRANSACTIONAL_BOUNDARY, Kind.CALL_IN_LOOP,
                Kind.EVENT_BOUNDARY, Kind.REQUIRED_PEER, Kind.AUDIENCE_ROUTE);
        List<Finding> findings = fixture().findings().stream()
                .filter(finding -> kinds.contains(finding.kind())).toList();
        assertEquals(kinds, findings.stream().map(Finding::kind).collect(Collectors.toSet()));
        for (Finding finding : findings) {
            assertNotNull(finding.kind());
            assertNotNull(finding.severity());
            assertFalse(finding.classes().isEmpty());
            assertFalse(finding.members().isEmpty());
            assertTrue(finding.classes().stream().noneMatch(String::isBlank));
            assertTrue(finding.members().stream().noneMatch(String::isBlank));
            assertFalse(finding.message().isBlank());
            assertFalse(finding.fix().isBlank());
        }
    }

    @Test
    void ac_rep_17_cost_and_info_evidence_roles_survive_into_json_and_markdown() throws IOException {
        ExtractionReport report = fixture();
        Map<String, Object> json = ExtractionReportWritersTest.parseJson(ReportWriters.json(report));
        assertEquals(report.findings().stream().map(ExtractionReportWritersTest::fields).toList(),
                json.get("findings"));
        assertEquals(ExtractionReportWritersTest.withoutRecording(json),
                ExtractionReportWritersTest.parseMarkdown(ReportWriters.markdown(report)));
        Map<Kind, Set<List<String>>> keys = new java.util.EnumMap<>(Kind.class);
        for (int i = 0; i < report.findings().size(); i++) {
            keys.computeIfAbsent(report.findings().get(i).kind(), kind -> new java.util.HashSet<>())
                    .add(List.copyOf(ExtractionReportWritersTest.evidence(json, i).keySet()));
        }
        assertEquals(Map.of(Kind.REMOTE_CALL_SITE, Set.of(List.of("caller", "callee", "count")),
                Kind.TRANSACTIONAL_BOUNDARY, Set.of(List.of("caller", "member", "count")),
                Kind.CALL_IN_LOOP, Set.of(List.of("caller", "callee", "member")),
                Kind.EVENT_BOUNDARY, Set.of(List.of("event", "direction", "count")),
                Kind.REQUIRED_PEER, Set.of(List.of("peer")),
                Kind.AUDIENCE_ROUTE, Set.of(List.of("member"))), keys);
    }

    @Test
    void ac_rep_20_cost_and_info_kinds_are_never_blockers() throws IOException {
        Map<Kind, Severity> expected = Map.of(Kind.REMOTE_CALL_SITE, Severity.COST,
                Kind.TRANSACTIONAL_BOUNDARY, Severity.COST, Kind.CALL_IN_LOOP, Severity.COST,
                Kind.EVENT_BOUNDARY, Severity.COST, Kind.REQUIRED_PEER, Severity.INFO,
                Kind.AUDIENCE_ROUTE, Severity.INFO);
        List<Finding> findings = fixture().findings().stream()
                .filter(finding -> expected.containsKey(finding.kind())).toList();
        assertEquals(expected.keySet(), findings.stream().map(Finding::kind).collect(Collectors.toSet()));
        for (Finding finding : findings) assertEquals(expected.get(finding.kind()), finding.severity());
        assertTrue(findings.stream().noneMatch(finding -> finding.severity() == Severity.BLOCKER));
    }

    @Test
    void ac_rep_13_publications_without_a_staying_consumer_do_not_cross() throws IOException {
        String path = "META-INF/topolith/modules/order.properties";
        String descriptor = Files.readString(Path.of("src/test/resources/cost-fixture").resolve(path))
                .replace("publishes=" + ROOT + "order.api.OrderEvent",
                        "publishes=" + ROOT + "order.api.OrderEvent," + ROOT + "order.api.LocalEvent");
        List<Finding> events = kind(fixture(List.of(), Map.of(path, descriptor)), Kind.EVENT_BOUNDARY);
        assertEquals(2, events.size());
        assertTrue(events.stream().noneMatch(finding -> finding.classes().contains(ROOT + "order.api.LocalEvent")));
    }

    @Test
    void ac_rep_15_yaml_prefixes_resolve_and_conflicting_packaged_prefixes_are_unresolved() throws IOException {
        String yaml = "topolith:\n  audiences:\n    public:\n      path: /api/\n    admin:\n      path: /manage\n";
        List<Finding> routes = kind(fixture(List.of(), Map.of("application.yml", yaml)), Kind.AUDIENCE_ROUTE);
        assertTrue(routes.stream().anyMatch(finding -> finding.message().contains("/manage/order/orders/admin")));
        assertTrue(routes.stream().anyMatch(finding -> finding.message().contains("/api/order/orders/list")));
        // The host chooses a profile at runtime; the static report must not silently pick one prefix.
        Path config = temp.resolve("config");
        Files.writeString(config.resolve("application-local.properties"), "topolith.audiences.public.path=/other\n");
        ExtractionReport conflict = ExtractionReport.analyze(List.of(temp.resolve("host"), config), "order",
                ExtractionReport.Options.defaults());
        Finding unresolved = kind(conflict, Kind.AUDIENCE_ROUTE).stream()
                .filter(finding -> source(finding).endsWith("#list")).findFirst().orElseThrow();
        assertTrue(unresolved.message().contains("public (route unresolved"));
        assertFalse(unresolved.message().contains("/api/order"));
        assertFalse(unresolved.message().contains("/other/order"));
    }


}
