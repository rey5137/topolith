package io.github.rey5137.topolith.core;

import io.github.rey5137.topolith.core.BoundaryBaseline.TablePair;
import io.github.rey5137.topolith.core.BoundaryBaseline.Violation;
import io.github.rey5137.topolith.core.internal.TableOwnership;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BoundaryBaselineTest {
    @Test
    void parse_ignores_blank_and_comment_lines() {
        String text = "# header\n\n  \na.B -> c.D$Inner\n# another\na.B -> c.D$Inner\ne.F -> c.G\n";
        assertEquals(Set.of(new Violation("a.B", "c.D$Inner"), new Violation("e.F", "c.G")),
                BoundaryBaseline.parse(text));
        assertEquals(2, BoundaryBaseline.parse(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)))
                .size());
    }

    @Test
    void parse_rejects_a_malformed_line() {
        assertThrows(IllegalArgumentException.class, () -> BoundaryBaseline.parse("a.B c.D"));
        assertThrows(IllegalArgumentException.class, () -> BoundaryBaseline.parse("a.B -> c.D -> e.F"));
    }

    @Test
    void format_sorts_dedupes_and_round_trips() {
        List<Violation> violations = List.of(new Violation("z.Z", "a.A"), new Violation("a.A", "b.B"),
                new Violation("a.A", "b.B"));
        String text = BoundaryBaseline.format(violations);
        assertEquals("a.A -> b.B\nz.Z -> a.A\n", text.substring(text.indexOf('\n') + 1));
        assertEquals(Set.copyOf(violations), BoundaryBaseline.parse(text));
    }

    @Test
    void ac_arch_53_round_trips_frozen_pairs_and_a_standalone_marker() {
        var marker = BoundaryBaseline.parseContents("table-frozen\n");
        assertTrue(marker.tableFrozen());
        assertTrue(marker.tables().isEmpty());
        assertEquals(marker, BoundaryBaseline.parseContents(BoundaryBaseline.format(marker)));
        String text = """
                old.Type -> new.Type
                table shop -> main:public.orders
                table shop -> ordersDataSource:inventory.public."Order -> Item"
                table-frozen
                """;
        var baseline = BoundaryBaseline.parseContents(text);
        assertEquals(Set.of(new TablePair("shop", "main", "public.orders"),
                new TablePair("shop", "ordersDataSource", "inventory.public.\"Order -> Item\"")), baseline.tables());
        assertTrue(baseline.tableFrozen());
        assertEquals(Set.of(new Violation("old.Type", "new.Type")), BoundaryBaseline.parse(text));
        assertEquals(baseline, BoundaryBaseline.parseContents(BoundaryBaseline.format(baseline)));
    }

    @Test
    void ac_arch_53_round_trips_quoted_data_sources_and_tables_without_a_schema() {
        var schemaLess = new TablePair("shop", "main", "orders");
        for (String bean : List.of("read:replica", "read.replica", "read\"replica", "read replica",
                "read->replica", "read\treplica", "read\nreplica")) {
            var qualified = new TablePair("shop", bean, "public.orders");
            var contents = new BoundaryBaseline.Contents(Set.of(), Set.of(schemaLess, qualified), true);
            String text = BoundaryBaseline.format(contents);
            assertTrue(text.contains("table shop -> \"" + bean.replace("\"", "\"\"") + "\":public.orders\n"), text);
            assertTrue(text.contains("table shop -> main:orders\n"), text);
            assertEquals(contents, BoundaryBaseline.parseContents(text));
        }
    }

    @Test
    void ac_arch_53_round_trips_resolved_names_with_nonbreaking_spaces() {
        var identity = new TableOwnership.Identity("main", "", "public", "Order\u00a0Line");
        var contents = new BoundaryBaseline.Contents(Set.of(),
                Set.of(new TablePair("shop", "main", identity.resolvedName())), true);
        String text = BoundaryBaseline.format(contents);
        assertEquals(contents, BoundaryBaseline.parseContents(text));
        assertTrue(text.contains("public.\"Order\u00a0Line\""), text);
    }

    @Test
    void ac_arch_53_names_invalid_table_module_id_and_resource() {
        String source = BoundaryBaseline.resource("shop");
        String line = "table BAD! -> main:public.orders";
        var failure = assertThrows(TopolithException.class, () -> BoundaryBaseline.readContents(
                new ByteArrayInputStream(("# comment\n" + line + "\n").getBytes(StandardCharsets.UTF_8)), source));
        assertEquals(TopolithCode.TL0030, failure.code());
        assertTrue(failure.getMessage().contains(source), failure.getMessage());
        assertTrue(failure.getMessage().contains(line), failure.getMessage());
    }

    @Test
    void ac_arch_53_rejects_malformed_table_lines_with_source_and_line() {
        String source = BoundaryBaseline.resource("shop");
        for (String line : List.of("table shop -> \"read:replica:public.orders", "table shop -> main:public...orders",
                "table shop -> :public.orders", "table shop -> main:public.\"orders",
                "table shop -> main:public.a -> b.c", "table shop -> orders", "table shop -> public.orders",
                "table shop -> catalog.public.orders", "table shop -> \"Order.Item\"",
                "table shop -> \"Catalog\"..orders")) {
            var input = new ByteArrayInputStream(line.getBytes(StandardCharsets.UTF_8));
            var failure = assertThrows(TopolithException.class, () -> BoundaryBaseline.readContents(input, source));
            assertTrue(failure.getMessage().contains("TL0030"), failure.getMessage());
            assertTrue(failure.getMessage().contains(source), failure.getMessage());
            assertTrue(failure.getMessage().contains(line), failure.getMessage());
        }
    }
}
