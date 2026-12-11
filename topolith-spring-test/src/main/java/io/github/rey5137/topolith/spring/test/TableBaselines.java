package io.github.rey5137.topolith.spring.test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import io.github.rey5137.topolith.core.BoundaryBaseline;
import io.github.rey5137.topolith.core.BoundaryBaseline.Contents;
import io.github.rey5137.topolith.core.BoundaryBaseline.TablePair;
import io.github.rey5137.topolith.core.internal.TableOwnership.Identity;
import io.github.rey5137.topolith.spring.boot.internal.BaselineResources;
import io.github.rey5137.topolith.spring.test.TableBaselineRun.Resource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class TableBaselines {
    private static final Logger LOG = LoggerFactory.getLogger(TableBaselines.class);
    private static final Contents EMPTY = new Contents(Set.of(), Set.of(), false);
    private final Map<String, Resource> resources;
    private final Set<TablePair> frozen;
    private final Set<TablePair> exercised = ConcurrentHashMap.newKeySet();
    private final boolean singleSource;
    private final boolean freeze;
    private final boolean prune;
    private final Supplier<TableBaselineRun> sessions;

    TableBaselines(ClassLoader loader, Set<String> modules, boolean singleSource, boolean freeze, boolean prune) {
        this(loader, modules, singleSource, freeze, prune, RecordingSession::currentTableBaselines);
    }

    TableBaselines(ClassLoader loader, Set<String> modules, boolean singleSource, boolean freeze, boolean prune,
            Supplier<TableBaselineRun> sessions) {
        this.singleSource = singleSource;
        this.freeze = freeze;
        this.prune = prune;
        this.sessions = sessions;
        TableBaselineRun run = sessions.get();
        if (run == null && (freeze || prune)) {
            LOG.warn("Table baseline freeze and prune require a JUnit Platform launcher session. No changes written.");
        }
        Map<String, Resource> files = new HashMap<>();
        Set<TablePair> loaded = new HashSet<>();
        try {
            for (String module : modules) {
                var roots = BaselineResources.descriptorRoots(loader, module);
                var url = BaselineResources.find(loader, module, roots);
                Path path = path(module, url, roots);
                String source = path != null ? path.toString()
                        : url == null ? BoundaryBaseline.resource(module) : url.toString();
                Contents baseline = url == null ? EMPTY : BoundaryBaseline.readContents(url.openStream(), source);
                if (run != null && freeze && baseline.tableFrozen()) throw TableBaselineRun.alreadyFrozen(source);
                baseline.tables().stream().filter(pair -> pair.module().equals(module)).forEach(loaded::add);
                files.put(module, new Resource(source, path, baseline));
            }
        } catch (IOException ex) {
            throw new UncheckedIOException("Cannot read table baselines", ex);
        } catch (URISyntaxException ex) {
            throw new IllegalStateException("Invalid baseline resource URI", ex);
        }
        resources = Map.copyOf(files);
        frozen = Set.copyOf(loaded);
        if (run != null) {
            resources.values().forEach(resource -> run.collect(resource, freeze, prune, null));
        }
    }

    private static Path path(String module, URL url, Set<String> roots) throws IOException, URISyntaxException {
        if (url != null) return "file".equals(url.getProtocol()) ? Path.of(url.toURI()).toRealPath() : null;
        if (roots.size() != 1) return null;
        URI root = new URI(roots.iterator().next());
        if (!"file".equals(root.getScheme())) return null;
        return Path.of(root).toRealPath().resolve(BoundaryBaseline.resource(module));
    }

    boolean observe(String module, Identity table) {
        var pair = new TablePair(module, singleSource ? null : table.dataSource(), table.resolvedName());
        TableBaselineRun run = sessions.get();
        if (run != null) run.collect(resources.get(module), freeze, prune, pair);
        if (!frozen.contains(pair)) return false;
        exercised.add(pair);
        return true;
    }

    List<String> stale() {
        return frozen.stream().filter(pair -> !exercised.contains(pair)).map(TablePair::toString).sorted().toList();
    }
}
