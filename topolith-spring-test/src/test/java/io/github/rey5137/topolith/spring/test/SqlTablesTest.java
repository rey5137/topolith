package io.github.rey5137.topolith.spring.test;

import io.github.rey5137.topolith.core.internal.TableOwnership.Name;
import io.github.rey5137.topolith.core.internal.TableOwnership.Naming;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SqlTablesTest {
    private static final Naming NAMING = new Naming("public", false, true);

    @Test
    void ac_arch_49_with_resolves_physical_tables_and_ignores_cte_references() throws Exception {
        assertThat(SqlTables.read("""
                with orders as (select * from orders), paid as (select * from orders)
                select * from paid join ledger.public."Payments" on paid.id = "Payments".id
                """, NAMING)).containsExactlyInAnyOrder(
                new Name("", "", "orders"), new Name("ledger", "public", "\"Payments\""));
    }

    @Test
    void ac_arch_49_recursive_cte_keeps_qualified_table_with_the_same_name() throws Exception {
        assertThat(SqlTables.read("""
                with recursive orders(id) as (select id from public.orders union all select id + 1 from orders)
                select * from orders
                """, NAMING)).containsExactly(new Name("", "public", "orders"));
    }

    @Test
    void ac_arch_49_merge_and_upsert_include_target_source_and_subqueries() throws Exception {
        assertThat(SqlTables.read("""
                merge into public.orders o using (select id from payments) p on o.id = p.id
                when matched then update set id = (select id from adjustments)
                """, NAMING)).containsExactlyInAnyOrder(new Name("", "public", "orders"),
                new Name("", "", "payments"), new Name("", "", "adjustments"));
        assertThat(SqlTables.read("""
                insert into public.orders (id) select id from payments
                on conflict (id) do update set id = (select id from adjustments)
                """, NAMING)).containsExactlyInAnyOrder(new Name("", "public", "orders"),
                new Name("", "", "payments"), new Name("", "", "adjustments"));
    }

    @Test
    void ac_arch_49_update_target_alias_resolves_to_the_from_table() throws Exception {
        assertThat(SqlTables.read("update payments set done=1 from dbo.host_jobs as payments", NAMING))
                .containsExactly(new Name("", "dbo", "host_jobs"));
        assertThat(SqlTables.read("update dbo.payments set done=1", NAMING))
                .containsExactly(new Name("", "dbo", "payments"));
    }

    @Test
    void ac_arch_49_explicit_update_target_alias_keeps_the_physical_table() throws Exception {
        assertThat(SqlTables.read("update payments as p set done = 1 from host_jobs as payments "
                + "where p.id = payments.id", NAMING))
                .containsExactlyInAnyOrder(new Name("", "", "payments"), new Name("", "", "host_jobs"));
    }
}
