package io.github.rey5137.topolith.tooling.internal;

import io.github.rey5137.topolith.core.internal.MigrationTableNames.Table;

import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MigrationTablesToolingTest {
    private Set<String> tables(String extension, String text) {
        return MigrationTables.touched(new ClassPathModel.Migration("host!/db/shared/test." + extension,
                "db/shared/test." + extension, null, text)).stream().map(Table::toString)
                .collect(Collectors.toSet());
    }

    @Test
    void ac_rep_09_sql_exact_ddl_names_skip_comments_values_and_dollar_quoted_bodies() {
        assertEquals(Set.of("Order", "schema.named", "case_sensitive", "column_table", "with--comment"),
                tables("sql", """
                        CREATE TABLE IF NOT EXISTS "Order" (id integer);
                        ALTER TABLE IF EXISTS schema.`named` ADD COLUMN value integer;
                        CREATE TABLE [case_sensitive] (id integer);
                        ALTER TABLE column_table ADD COLUMN value integer;
                        CREATE TABLE "with--comment" (id integer);
                        -- CREATE TABLE ignored_line (id integer);
                        /* outer /* nested */ CREATE TABLE ignored_block (id integer); */
                        INSERT INTO audit_log VALUES ('CREATE TABLE ignored_value (id integer)');
                        SELECT $$ALTER TABLE ignored_dollar ADD COLUMN value integer$$;
                        SELECT $body$CREATE TABLE ignored_body (id integer)$body$;
                        """));
    }

    @Test
    void ac_arch_49_sql_reads_whole_unicode_identifiers_and_qualified_parts() {
        assertEquals(Set.of("café", "catalog.schéma.café$tag$", "$prix_９", "cafe\u0301", "𐐀_name", "déjà",
                "Schéma.Order\"Item", "fin"), tables("sql", """
                CREATE TABLE café(id integer);
                CREATE TABLE catalog . schéma.café$tag$ (id integer);
                CREATE TABLE $prix_９ /* columns follow */ (id integer);
                CREATE TABLE cafe\u0301 (id integer);
                CREATE TABLE 𐐀_name (id integer);
                ALTER TABLE déjà* ADD COLUMN value integer;
                CREATE TABLE "Schéma"."Order""Item" AS SELECT 1;
                CREATE TABLE fin"""));
    }

    @Test
    void ac_arch_49_sql_reads_a_whole_backtick_quoted_identifier() {
        assertEquals(Set.of("orders café`archive"), tables("sql", "CREATE TABLE `orders café``archive`(id int);"));
    }

    @Test
    void ac_arch_49_sql_reads_a_whole_bracket_quoted_identifier() {
        assertEquals(Set.of("orders café]archive"), tables("sql", "CREATE TABLE [orders café]]archive](id int);"));
    }

    @Test
    void ac_rep_09_liquibase_xml_json_and_yaml_names_are_literal_evidence() {
        assertEquals(Set.of("Order"), tables("xml", """
                <databaseChangeLog>
                  <!-- <createTable tableName="ignored"/> -->
                  <createTable tableName="Order"/>
                  <comment><![CDATA[tableName="ignored_cdata"]]></comment>
                </databaseChangeLog>
                """));
        assertEquals(Set.of("Order"), tables("json", """
                {"changes":[{"createTable":{"tableName":"Order"}}],
                 "description":"tableName: ignored", "comment":"\\"tableName\\":\\"ignored\\""}
                """));
        assertEquals(Set.of("Order", "named"), tables("yaml", """
                changes:
                  - createTable:
                      tableName: 'Order' # comment
                  - addColumn:
                      tableName: named
                # tableName: ignored_comment
                description: |
                  tableName: ignored_block
                comment: "tableName: ignored_value"
                """));
    }
    @Test
    void ac_rep_09_sql_keywords_inside_quoted_identifiers_are_not_statements() {
        assertEquals(Set.of("audit"), tables("sql", """
                CREATE TABLE audit ("CREATE TABLE orders" integer, `ALTER TABLE orders` integer,
                                    [CREATE TABLE orders] integer);
                """));
    }

    @Test
    void ac_rep_09_liquibase_preconditions_and_data_operations_do_not_change_table_schema() {
        assertEquals(Set.of("changed"), tables("xml", """
                <databaseChangeLog><preConditions><tableExists tableName="orders"/></preConditions>
                  <insert tableName="orders"/><createTable tableName="changed"/>
                </databaseChangeLog>
                """));
        assertEquals(Set.of("changed"), tables("json", """
                {"preConditions":[{"tableExists":{"tableName":"orders"}}],
                 "changes":[{"insert":{"tableName":"orders"}},{"addColumn":{"tableName":"changed"}}]}
                """));
        assertEquals(Set.of("changed"), tables("yaml", """
                preConditions:
                  - tableExists:
                      tableName: orders
                changes:
                  - insert:
                      tableName: orders
                  - addColumn:
                      tableName: changed
                """));
    }

    @Test
    void ac_rep_09_a_null_yaml_key_is_not_a_change() {
        assertEquals(Set.of("orders"), tables("yaml", """
                changes:
                  - ~: {tableName: ignored}
                  - createTable: {tableName: orders}
                """));
    }

    @Test
    void ac_rep_09_yaml_flow_mappings_are_parsed_as_changes() {
        assertEquals(Set.of("orders", "named"), tables("yaml", """
                changes:
                  - createTable: {tableName: orders}
                  - addColumn: {tableName: named}
                """));
    }

    @Test
    void ac_rep_09_migration_extension_dispatch_is_case_insensitive() {
        assertEquals(Set.of("orders"), tables("SQL", "CREATE TABLE orders (id integer)"));
        assertEquals(Set.of("orders"), tables("XML", "<createTable tableName=\"orders\"/>"));
        assertEquals(Set.of("orders"), tables("JSON", "{\"createTable\":{\"tableName\":\"orders\"}}"));
        assertEquals(Set.of("orders"), tables("YAML", "- createTable: {tableName: orders}"));
    }

    @Test
    void ac_rep_09_postgres_alter_table_only_preserves_the_table_name() {
        assertEquals(Set.of("orders", "Order"), tables("sql", """
                ALTER TABLE ONLY orders ADD COLUMN state integer;
                ALTER TABLE IF EXISTS ONLY "Order" ADD COLUMN state integer;
                """));
    }


    private static Set<Table> qualified(String extension, String text) {
        return MigrationTables.touched(new ClassPathModel.Migration("host!/db/shared/test." + extension,
                "db/shared/test." + extension, null, text));
    }

    @Test
    void ac_rep_09_catalog_and_schema_stay_with_the_table_name() {
        var plain = new Table("", "", "audit");
        var schema = new Table("", "ord", "audit");
        var catalog = new Table("cat", "ord", "audit");
        assertEquals(Set.of(plain, schema, catalog), qualified("sql", """
                CREATE TABLE audit (id integer);
                ALTER TABLE "ord".audit ADD COLUMN value integer;
                CREATE TABLE server.cat.ord.audit (id integer);
                """));
        assertEquals(Set.of(plain, schema, catalog), qualified("xml", """
                <databaseChangeLog>
                  <createTable tableName="audit"/>
                  <addColumn schemaName="ord" tableName="audit"/>
                  <createTable catalogName="cat" schemaName="ord" tableName="audit"/>
                </databaseChangeLog>
                """));
        assertEquals(Set.of(plain, schema, catalog), qualified("json", """
                {"changes":[{"createTable":{"tableName":"audit"}},
                 {"addColumn":{"schemaName":"ord","tableName":"audit"}},
                 {"createTable":{"catalogName":"cat","schemaName":"ord","tableName":"audit"}}]}
                """));
        assertEquals(Set.of(plain, schema, catalog), qualified("yaml", """
                changes:
                  - createTable: {tableName: audit}
                  - addColumn: {schemaName: ord, tableName: audit}
                  - createTable: {catalogName: cat, schemaName: ord, tableName: audit}
                """));
        assertEquals("cat.ord.audit", catalog.toString());
        assertEquals("audit", plain.toString());
    }
}
