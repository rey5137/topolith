package io.github.rey5137.topolith.maven;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.List;

import static io.github.rey5137.topolith.maven.OfflineMavenFixture.required;
import static org.junit.jupiter.api.Assertions.*;

class AdoptMojoIntegrationTest {
    @TempDir Path temp;

    @Test
    @Timeout(145)
    void ac_adopt_03_ac_adopt_13_ac_adopt_14_ac_adopt_20_one_reactor_owner_applies_once() throws Exception {
        Path repository = temp.resolve("repository");
        OfflineMavenFixture.installReactor(repository, List.of("core", "tooling", "maven-plugin"));
        Path settings = temp.resolve("settings.xml");
        Files.writeString(settings, "<settings xmlns=\"http://maven.apache.org/SETTINGS/1.0.0\"/>");
        Path project = temp.resolve("reactor");
        copyPoms(project);
        Path library = project.resolve("library");
        Path runner = project.resolve("runner");
        write(library.resolve("src/main/java/example/acct/api/Account.java"),
                "package example.acct.api; public interface Account {}\n");
        write(library.resolve("src/main/java/example/acct/package-info.java"), """
                @io.github.rey5137.topolith.annotation.TopolithModule(id = "acct", api = "example.acct.api")
                package example.acct;
                """);
        write(library.resolve("src/main/java/example/acct/Accounts.java"),
                "package example.acct; public class Accounts implements example.acct.api.Account {}\n");
        write(runner.resolve("src/main/java/example/runner/App.java"),
                "package example.runner; public class App { public static void main(String[] args) {} }\n");
        String sql = "create table account(id int);\n";
        Path resources = library.resolve("src/main/resources");
        Path source = resources.resolve("db/migration/V1__init.sql");
        Path moved = resources.resolve("db/modules/acct/V1__init.sql");
        write(source, sql);
        Path libraryClasses = library.resolve("target/classes");
        Path runnerClasses = runner.resolve("target/classes");
        OfflineMavenFixture.build(project, repository, settings, temp.resolve("compile.log"), 0, List.of("compile"));
        assertEquals(sql, Files.readString(libraryClasses.resolve("db/migration/V1__init.sql")));
        assertTrue(Files.isRegularFile(runnerClasses.resolve("example/runner/App.class")));

        String goal = "io.github.rey5137:topolith-maven-plugin:" + required("version") + ":adopt";
        var apply = List.of("-Dtopolith.module=acct", "-Dtopolith.adopt.apply=true", "-Dtopolith.adopt.dialect=h2",
                "compile", goal);
        Path firstLog = temp.resolve("first-apply.log");
        OfflineMavenFixture.build(project, repository, settings, firstLog, 0, apply);
        assertApplied(project, firstLog, source, moved, sql);
        Path history = runner.resolve("target/topolith/adopt/acct-history.sql");
        String historySql = Files.readString(history);
        assertTrue(historySql.contains("CREATE TABLE \"flyway_schema_history_acct\""), historySql);

        // Refresh both compiled outputs so the second apply reads the source tree produced by the first.
        Files.move(libraryClasses, temp.resolve("original-library-classes"));
        Files.move(runnerClasses, temp.resolve("original-runner-classes"));
        Files.setLastModifiedTime(moved, FileTime.from(Instant.parse("2020-01-01T00:00:00Z")));
        FileTime before = Files.getLastModifiedTime(moved);
        Path secondLog = temp.resolve("second-apply.log");
        OfflineMavenFixture.build(project, repository, settings, secondLog, 0, apply);
        assertApplied(project, secondLog, source, moved, sql);
        assertEquals(before, Files.getLastModifiedTime(moved));
        assertEquals(historySql, Files.readString(history));
    }

    private void copyPoms(Path project) throws IOException {
        for (String pom : List.of("pom.xml", "library/pom.xml", "runner/pom.xml")) {
            try (var input = getClass().getResourceAsStream("/adopt-it/" + pom)) {
                assertNotNull(input, pom);
                write(project.resolve(pom), new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)
                        .replace("@topolithVersion@", required("version"))
                        .replace("@bootVersion@", required("bootVersion")));
            }
        }
    }

    private static void assertApplied(Path project, Path log, Path source, Path moved, String sql) throws IOException {
        assertFalse(Files.exists(source));
        assertEquals(sql, Files.readString(moved));
        String output = Files.readString(log);
        assertFalse(output.contains("TL0098"), output);
        assertEquals(1, output.lines().filter(line -> line.contains("Wrote adoption report")).count(), output);
        Path reports = project.resolve("runner/target/topolith/adopt");
        try (var paths = Files.walk(project)) {
            assertEquals(List.of(reports.resolve("acct-history.sql"), reports.resolve("acct.json"),
                    reports.resolve("acct.md")), paths.filter(Files::isRegularFile)
                    .filter(path -> path.getParent().endsWith("target/topolith/adopt")).sorted().toList());
        }
    }

    private static void write(Path path, String content) throws IOException {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }
}
