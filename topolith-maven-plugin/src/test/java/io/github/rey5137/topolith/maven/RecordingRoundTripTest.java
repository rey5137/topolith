package io.github.rey5137.topolith.maven;

import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.core.internal.SqlHitEvidence;
import io.github.rey5137.topolith.spring.test.RecordingWriterFixture;
import org.apache.maven.plugin.MojoFailureException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecordingRoundTripTest {
    @TempDir Path root;

    @Test
    void ac_test_49_actual_session_files_round_trip_through_the_finalizer() throws Exception {
        var fixture = new RecordingMojoFixture(root);
        fixture.prepare();
        RecordingWriterFixture.write(Path.of(fixture.project.getProperties().getProperty(RecordingBuild.DIRECTORY)),
                fixture.run.id);
        var rows = Files.readAllLines(fixture.run.directory.resolve("example.RoundTrip.jsonl"));
        assertEquals(3, rows.size());
        assertEquals(1L, RecordingBuild.object(
                io.github.rey5137.topolith.core.internal.RecordingFiles.parse(rows.getLast())).get("attributed"));
        RecordingVerification.verify(fixture.run.directory, fixture.run.id, fixture.manifest(),
                Set.of("example.RoundTrip", "example.Empty"));
        fixture.executed("example.RoundTrip", "example.Empty");
        fixture.finish.execute();
        assertEquals("complete", fixture.manifest().get("status"));
        var hits = SqlHitEvidence.read(fixture.run.directory, fixture.run.id, fixture.manifest());
        assertEquals(List.of(BigInteger.TWO), List.copyOf(hits.values()));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ac_rep_37_maven_finalization_rejects_malformed_or_interrupted_sql(boolean interrupted) throws Exception {
        var fixture = new RecordingMojoFixture(root);
        fixture.prepare();
        RecordingWriterFixture.write(Path.of(fixture.project.getProperties().getProperty(RecordingBuild.DIRECTORY)),
                fixture.run.id);
        fixture.executed("example.RoundTrip", "example.Empty");
        Path scratch = fixture.run.directory.resolve("sql/sidecar.tmp");
        if (interrupted) {
            Files.writeString(scratch, "abandoned");
        } else {
            var paths = (List<?>) fixture.manifest().get("sql-files");
            Files.writeString(fixture.run.directory.resolve(paths.getFirst().toString()), "broken\n");
        }
        String message = assertThrows(MojoFailureException.class, fixture.finish::execute).getMessage();
        assertTrue(message.startsWith(interrupted ? "TL0084:" : "TL0083:"), message);
        assertEquals("failed", fixture.manifest().get("status"));
        assertFalse(Files.exists(scratch));
    }

    @Test
    void ac_rep_37_sidecar_publication_failure_persists_the_failed_participant_and_audit() throws Exception {
        var fixture = new RecordingMojoFixture(root);
        fixture.prepare();
        Files.writeString(fixture.run.directory.resolve("sql"), "not a directory");
        Path calls = Path.of(fixture.project.getProperties().getProperty(RecordingBuild.DIRECTORY));

        var failure = assertThrows(TopolithException.class,
                () -> RecordingWriterFixture.write(calls, fixture.run.id));
        assertTrue(failure.getMessage().startsWith("TL0084:"), failure.getMessage());
        assertTrue(failure.getMessage().contains("sql/"), failure.getMessage());
        var manifest = fixture.manifest();
        assertEquals("failed", manifest.get("status"));
        var participant = RecordingBuild.object(((List<?>) manifest.get("participants")).getFirst());
        assertEquals("failed", participant.get("status"));
        assertFalse(participant.containsKey("sql-files"));
        assertTrue(manifest.get("contexts").toString().contains("publication-failed"));
    }
}
