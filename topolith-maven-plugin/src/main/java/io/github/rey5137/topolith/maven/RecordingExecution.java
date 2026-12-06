package io.github.rey5137.topolith.maven;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;

import org.apache.maven.plugin.MojoExecution;
import org.apache.maven.plugin.PluginParameterExpressionEvaluator;
import org.codehaus.plexus.util.xml.Xpp3Dom;
import org.w3c.dom.Element;

/** Reports belong to one observed execution only if its write changed their identity, time or contents. */
final class RecordingExecution {
    private final RecordingBuild run;
    private final MojoExecution mojo;
    private Path directory;
    private Path summary;
    private Map<Path, Stamp> before;
    private Set<String> classes;
    private Exception failure;
    private boolean finished;

    RecordingExecution(RecordingBuild run, MojoExecution mojo) {
        this.run = run;
        this.mojo = mojo;
        try {
            for (String key : new String[] {RecordingBuild.FLAG, RecordingBuild.ID, RecordingBuild.DIRECTORY}) {
                String expected = key.equals(RecordingBuild.FLAG) ? "true"
                        : run.project.getProperties().getProperty(key);
                String actual = value("systemPropertyVariables/" + key, "");
                boolean matches = key.equals(RecordingBuild.DIRECTORY)
                        ? !actual.isBlank() && path(expected).equals(path(actual)) : expected.equals(actual);
                if (!matches) {
                    throw RecordingBuild.unavailable("Missing recording systemPropertyVariables wiring: " + key);
                }
            }
            String plugin = mojo.getArtifactId().equals("maven-surefire-plugin") ? "surefire" : "failsafe";
            directory = path(value("reportsDirectory", run.project.getBuild().getDirectory() + "/" + plugin
                    + "-reports"));
            summary = path(value("summaryFile", run.project.getBuild().getDirectory()
                    + "/failsafe-reports/failsafe-summary.xml"));
            before = snapshot();
        } catch (Exception error) { failure = error; }
    }

    private String value(String name, String fallback) throws Exception {
        Xpp3Dom element = mojo.getConfiguration();
        for (String part : name.split("/")) element = element == null ? null : element.getChild(part);
        if (element == null || element.getValue() == null) return fallback;
        Object value = new PluginParameterExpressionEvaluator(run.session, mojo).evaluate(element.getValue());
        if (value == null || value.toString().contains("${")) {
            throw RecordingBuild.unavailable("Unresolved test configuration: " + name);
        }
        return value.toString();
    }

    private Path path(String text) {
        Path path = Path.of(text);
        return (path.isAbsolute() ? path : run.project.getBasedir().toPath().resolve(path))
                .toAbsolutePath().normalize();
    }

    private Map<Path, Stamp> snapshot() throws Exception {
        Map<Path, Stamp> result = new LinkedHashMap<>();
        if (Files.exists(directory)) {
            try (var paths = Files.list(directory)) {
                for (Path file : paths.sorted().toList()) {
                    String name = file.getFileName().toString();
                    if ((name.startsWith("TEST-") && name.endsWith(".xml")) || name.endsWith(".dump")
                            || name.endsWith(".dumpstream")) result.put(file, stamp(file));
                }
            }
        }
        if (mojo.getArtifactId().equals("maven-failsafe-plugin") && Files.exists(summary)) {
            result.put(summary, stamp(summary));
        }
        return result;
    }

    private static Stamp stamp(Path file) throws Exception {
        BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class);
        return new Stamp(attributes.fileKey(), attributes.lastModifiedTime().toString(),
                Arrays.toString(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file))));
    }

    synchronized void finish(Exception executionFailure) {
        finished = true;
        if (failure != null) return;
        if (executionFailure != null) { failure = executionFailure; return; }
        try {
            if (!Files.isDirectory(directory)) throw RecordingBuild.unavailable("Reports unavailable: " + directory);
            Map<Path, Stamp> after = snapshot();
            TreeSet<String> inventory = new TreeSet<>();
            for (var entry : after.entrySet()) {
                Path file = entry.getKey();
                if (entry.getValue().equals(before.get(file))) continue;
                if (file.toString().endsWith(".dump") || file.toString().endsWith(".dumpstream")) {
                    throw RecordingBuild.unavailable("Fork crash/timeout diagnostics: " + file);
                }
                Element report = xml(file);
                if (file.equals(summary)) {
                    if ("true".equals(report.getAttribute("timeout"))) {
                        throw RecordingBuild.unavailable("Fork timeout in " + file);
                    }
                    var messages = report.getElementsByTagName("failureMessage");
                    if (messages.getLength() > 0 && !messages.item(0).getTextContent().isBlank()) {
                        throw RecordingBuild.unavailable("Fork failure in " + file);
                    }
                    continue;
                }
                if (!report.getTagName().equals("testsuite")) {
                    throw RecordingBuild.unavailable("Unavailable execution inventory: " + file);
                }
                var cases = report.getElementsByTagName("testcase");
                for (int i = 0; i < cases.getLength(); i++) {
                    String name = ((Element) cases.item(i)).getAttribute("classname");
                    if (name.isBlank() || name.contains("/") || name.contains("\\")) {
                        throw RecordingBuild.unavailable("Missing binary test class in " + file);
                    }
                    inventory.add(name);
                }
                if (cases.getLength() == 0) {
                    String name = report.getAttribute("name");
                    if (!name.isBlank()) inventory.add(name);
                }
            }
            if (mojo.getArtifactId().equals("maven-failsafe-plugin")
                    && (!after.containsKey(summary) || after.get(summary).equals(before.get(summary)))) {
                throw RecordingBuild.unavailable("Current Failsafe results unavailable: " + summary);
            }
            if (inventory.isEmpty()) throw RecordingBuild.unavailable("No current-execution TEST-*.xml inventory");
            classes = inventory;
        } catch (Exception error) { failure = error; }
    }

    synchronized boolean finished() { return finished; }

    synchronized Set<String> inventory() {
        if (!finished) throw RecordingBuild.unavailable("Test JVMs have not exited");
        if (failure != null) throw RecordingBuild.unavailable("Execution results unavailable: " + failure.getMessage());
        return classes;
    }

    private static Element xml(Path file) throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        try (var input = Files.newInputStream(file)) {
            return factory.newDocumentBuilder().parse(input).getDocumentElement();
        }
    }

    private record Stamp(Object key, String modified, String digest) { }
}
