package io.github.rey5137.topolith.spring.test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import io.github.rey5137.topolith.core.BoundaryBaseline;
import io.github.rey5137.topolith.core.BoundaryBaseline.Contents;
import io.github.rey5137.topolith.core.BoundaryBaseline.TablePair;
import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.core.internal.RecordingFiles;

/** Collects table hits from all contexts before changing a baseline at launcher-session close. */
final class TableBaselineRun {
    private final Map<String, Changes> byResource = new TreeMap<>();
    private boolean finished;

    record Resource(String source, Path path, Contents loaded) {
        Contents current() throws IOException {
            if (path == null) return loaded;
            if (!Files.exists(path)) return new Contents(Set.of(), Set.of(), false);
            return BoundaryBaseline.readContents(Files.newInputStream(path), source);
        }
    }

    synchronized void collect(Resource resource, boolean freeze, boolean prune, TablePair hit) {
        if (finished) return;
        var changes = byResource.computeIfAbsent(resource.source(), source -> new Changes(resource));
        changes.freeze |= freeze;
        changes.prune |= prune;
        if (hit != null) changes.hits.add(hit);
    }

    synchronized void finish() {
        if (finished) return;
        finished = true;
        try {
            if (byResource.values().stream().anyMatch(changes -> changes.freeze || changes.prune)) {
                withWriteLock(this::publish);
            }
        } catch (IOException ex) {
            throw new UncheckedIOException("Cannot write table baselines", ex);
        } finally {
            byResource.clear();
        }
    }

    @FunctionalInterface
    interface BaselineWrite {
        void run() throws IOException;
    }

    static synchronized void withWriteLock(BaselineWrite write) throws IOException {
        // Keep the lock inode stable across atomic baseline replacement and across test JVMs.
        String lockName = "topolith-table-baselines-" + System.getProperty("user.name").hashCode() + ".lock";
        Path lock = Path.of(System.getProperty("java.io.tmpdir"), lockName);
        try (var channel = FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                var held = channel.lock()) {
            write.run();
        }
    }

    private void publish() throws IOException {
        Map<Path, Contents> updates = new TreeMap<>();
        for (var changes : byResource.values()) {
            changes.stage(updates);
        }
        for (var update : updates.entrySet()) {
            RecordingFiles.atomic(update.getKey(), BoundaryBaseline.format(update.getValue()));
        }
    }

    static TopolithException alreadyFrozen(String source) {
        return new TopolithException(new Diagnostic(TopolithCode.TL0030,
                "Baseline '" + source + "' already contains table-frozen.",
                "Remove the freeze setting. Table baselines can only shrink after the first freeze."));
    }

    private static final class Changes {
        final Resource resource;
        final Set<TablePair> hits = new HashSet<>();
        boolean freeze;
        boolean prune;

        Changes(Resource resource) {
            this.resource = resource;
        }

        void stage(Map<Path, Contents> updates) throws IOException {
            if (!freeze && !prune) return;
            Contents current = resource.current();
            if (freeze && current.tableFrozen()) throw alreadyFrozen(resource.source());
            Set<TablePair> pairs = new HashSet<>(current.tables());
            if (prune) pairs.retainAll(hits);
            if (freeze) pairs.addAll(hits);
            boolean exists = resource.path() != null && Files.exists(resource.path());
            boolean mark = freeze && (exists || !current.tables().isEmpty() || !hits.isEmpty());
            if (!mark && pairs.equals(current.tables())) return;
            if (resource.path() == null) {
                throw new TopolithException(new Diagnostic(TopolithCode.TL0030,
                        "Baseline '" + resource.source() + "' has no writable classpath location.",
                        "Run freeze or prune with the module baseline in a writable resource directory."));
            }
            updates.put(resource.path(), new Contents(current.violations(), pairs, current.tableFrozen() || mark));
        }
    }
}
