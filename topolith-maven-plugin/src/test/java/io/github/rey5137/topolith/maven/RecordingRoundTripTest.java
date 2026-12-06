package io.github.rey5137.topolith.maven;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import io.github.rey5137.topolith.spring.test.RecordingWriterFixture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
    }
}
