package io.github.rey5137.topolith.maven;

import java.nio.file.Files;
import java.nio.file.Path;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPathFactory;

import org.apache.maven.execution.AbstractExecutionListener;
import org.apache.maven.execution.DefaultMavenExecutionRequest;
import org.apache.maven.execution.DefaultMavenExecutionResult;
import org.apache.maven.execution.ExecutionEvent;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.plugin.MojoFailureException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class PrepareRecordingMojoTest {
    @TempDir Path temp;

    @Test
    void ac_test_50_generated_claim_absolute_properties_and_duplicate_prepare() throws Exception {
        RecordingMojoFixture fixture = new RecordingMojoFixture(temp);
        fixture.prepare();
        String id = fixture.run.id;
        byte[] claim = Files.readAllBytes(fixture.run.directory.resolve("claim.json"));
        assertTrue(fixture.run.root.isAbsolute());
        assertEquals(temp.resolve("custom-build/topolith/calls"), fixture.run.root);
        assertEquals(id, fixture.project.getProperties().getProperty(RecordingBuild.ID));
        assertEquals(fixture.run.root.toString(),
                fixture.project.getProperties().getProperty(RecordingBuild.DIRECTORY));
        fixture.prepare();
        assertEquals(id, fixture.run.id);
        assertArrayEquals(claim, Files.readAllBytes(fixture.run.directory.resolve("claim.json")));
        assertEquals("maven-executions", fixture.manifest().get("coverage-scope"));
        assertEquals("open", fixture.manifest().get("status"));
        fixture.prepare.session = new MavenSession(null, null, new DefaultMavenExecutionRequest(),
                new DefaultMavenExecutionResult());
        fixture.prepare.execute();
        assertNotEquals(id, fixture.project.getProperties().getProperty(RecordingBuild.ID));
        assertArrayEquals(claim, Files.readAllBytes(fixture.run.directory.resolve("claim.json")));
    }

    @Test
    void ac_test_50_reactor_projects_are_isolated_and_absolute_override_is_normalized() throws Exception {
        RecordingMojoFixture first = new RecordingMojoFixture(temp.resolve("one"));
        RecordingMojoFixture second = new RecordingMojoFixture(temp.resolve("two"));
        second.prepare.session = first.session;
        first.session.getUserProperties().setProperty(RecordingBuild.DIRECTORY,
                temp.resolve("root/../shared").toString());
        first.prepare();
        second.prepare.execute();
        RecordingBuild other = RecordingBuild.current(second.project, first.session);
        assertNotEquals(first.run.id, other.id);
        assertEquals(temp.resolve("shared"), first.run.root);
        assertEquals(first.run.root, other.root);
        assertNull(first.session.getUserProperties().getProperty(RecordingBuild.ID));
    }

    @Test
    void ac_test_50_maven_id_and_relative_directory_overrides_fail_before_claiming() throws Exception {
        for (boolean user : new boolean[] {true, false}) {
            RecordingMojoFixture fixture = new RecordingMojoFixture(temp.resolve("id-" + user));
            (user ? fixture.session.getUserProperties() : fixture.project.getProperties())
                    .setProperty(RecordingBuild.ID, "foreign");
            assertTrue(assertThrows(MojoFailureException.class, fixture.prepare::execute)
                    .getMessage().startsWith("TL0084:"));
            assertFalse(Files.exists(fixture.temp.resolve("custom-build")));
        }
        RecordingMojoFixture fixture = new RecordingMojoFixture(temp.resolve("relative"));
        fixture.session.getUserProperties().setProperty(RecordingBuild.DIRECTORY, "relative");
        assertTrue(assertThrows(MojoFailureException.class, fixture.prepare::execute)
                .getMessage().startsWith("TL0084:"));
        assertFalse(Files.exists(fixture.temp.resolve("custom-build")));
    }

    @Test
    void ac_test_47_off_leaves_properties_listeners_and_old_files_untouched() throws Exception {
        RecordingMojoFixture fixture = new RecordingMojoFixture(temp);
        Files.writeString(temp.resolve("old.jsonl"), "old");
        var listener = new AbstractExecutionListener() { };
        fixture.session.getRequest().setExecutionListener(listener);
        fixture.prepare.recording = false;
        fixture.finish.recording = false;
        fixture.prepare.execute();
        fixture.finish.execute();
        assertSame(listener, fixture.session.getRequest().getExecutionListener());
        assertNull(fixture.project.getProperties().getProperty(RecordingBuild.ID));
        assertFalse(Files.exists(temp.resolve("custom-build")));
        assertEquals("old", Files.readString(temp.resolve("old.jsonl")));
        assertNull(RecordingBuild.find(fixture.project, fixture.session));
    }

    @Test
    void ac_test_50_goals_bind_initialize_and_verify_and_preserve_existing_event_listener() throws Exception {
        try (var stream = PrepareRecordingMojo.class.getResourceAsStream("/META-INF/maven/plugin.xml")) {
            var factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            var descriptor = factory.newDocumentBuilder().parse(stream);
            var xpath = XPathFactory.newInstance().newXPath();
            assertEquals("initialize",
                    xpath.evaluate("/plugin/mojos/mojo[goal='prepare-recording']/phase", descriptor));
            assertEquals("verify", xpath.evaluate("/plugin/mojos/mojo[goal='finalize-recording']/phase", descriptor));
        }
        RecordingMojoFixture fixture = new RecordingMojoFixture(temp);
        int[] events = {0};
        fixture.session.getRequest().setExecutionListener(new AbstractExecutionListener() {
            @Override public void mojoStarted(ExecutionEvent event) { events[0]++; }
            @Override public void mojoSucceeded(ExecutionEvent event) { events[0]++; }
        });
        fixture.prepare();
        fixture.prepare();
        fixture.executed("example.ZeroTest");
        fixture.participant("fork", "complete", "example.ZeroTest");
        fixture.finish.execute();
        assertEquals(2, events[0]);
        assertEquals("complete", fixture.manifest().get("status"));
    }

    @Test
    void ac_test_51_failed_test_goals_seal_once_preserve_failure_and_delegate() throws Exception {
        for (String plugin : java.util.List.of("surefire", "failsafe")) {
            RecordingMojoFixture fixture = new RecordingMojoFixture(temp.resolve(plugin));
            var warnings = new java.util.concurrent.CopyOnWriteArrayList<String>();
            fixture.prepare.setLog(new org.apache.maven.plugin.logging.SystemStreamLog() {
                @Override public void warn(CharSequence message) { warnings.add(message.toString()); }
            });
            var original = new IllegalStateException("original fork failure");
            fixture.session.getRequest().setExecutionListener(new AbstractExecutionListener() {
                @Override public void mojoFailed(ExecutionEvent event) {
                    assertSame(original, event.getException());
                }
            });
            fixture.prepare();
            var execution = fixture.execution(plugin, fixture.temp.resolve("reports"));
            fixture.event(execution, ExecutionEvent.Type.MojoStarted, null);
            fixture.event(execution, ExecutionEvent.Type.MojoFailed, original);
            assertEquals("failed", fixture.manifest().get("status"));
            byte[] sealed = Files.readAllBytes(fixture.run.directory.resolve("manifest.json"));
            fixture.event(execution, ExecutionEvent.Type.MojoFailed, original);
            fixture.event(null, ExecutionEvent.Type.SessionEnded, null);
            assertTrue(assertThrows(MojoFailureException.class, fixture.finish::execute)
                    .getMessage().contains("TL0084: Test execution recording-tests failed in project "));
            assertArrayEquals(sealed, Files.readAllBytes(fixture.run.directory.resolve("manifest.json")));
            assertEquals(1, warnings.size());
            assertTrue(warnings.getFirst().contains(fixture.project.getId()));
        }
    }

    @Test
    void ac_test_51_session_end_seals_open_reactor_runs_concurrently_but_preserves_complete() throws Exception {
        RecordingMojoFixture first = new RecordingMojoFixture(temp.resolve("first"));
        int[] delegated = {0};
        first.session.getRequest().setExecutionListener(new AbstractExecutionListener() {
            @Override public synchronized void sessionEnded(ExecutionEvent event) { delegated[0]++; }
        });
        first.prepare();
        first.executed("example.ZeroTest");
        first.participant("fork", "complete", "example.ZeroTest");
        first.finish.execute();
        RecordingMojoFixture second = new RecordingMojoFixture(temp.resolve("second"));
        second.prepare.session = first.session;
        second.prepare.execute();
        second.run = RecordingBuild.current(second.project, first.session);
        RecordingMojoFixture third = new RecordingMojoFixture(temp.resolve("third"));
        third.prepare.session = first.session;
        third.prepare.execute();
        third.run = RecordingBuild.current(third.project, first.session);
        java.util.stream.IntStream.range(0, 4).parallel()
                .forEach(ignored -> first.event(null, ExecutionEvent.Type.SessionEnded, null));
        assertEquals("complete", first.manifest().get("status"));
        for (var aborted : java.util.List.of(second, third)) {
            assertEquals("failed", aborted.manifest().get("status"));
            aborted.finish.session = first.session;
            assertEquals("TL0084: build ended before finalize-recording",
                    assertThrows(MojoFailureException.class, aborted.finish::execute).getMessage());
        }
        assertEquals(4, delegated[0]);
    }
}
