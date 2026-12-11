package io.github.rey5137.topolith.spring.boot.internal;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Set;
import java.util.TreeSet;

import io.github.rey5137.topolith.core.BoundaryBaseline;
import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.core.internal.BaselineRoots;

/** Resolves the packaged baseline for both boundary and data-ownership checks (D-63). */
@Incubating
public final class BaselineResources {
    private static final String MODULES = "META-INF/topolith/modules/";

    private BaselineResources() {
    }

    /** The class-path roots that hold this module's descriptor. */
    public static Set<String> descriptorRoots(ClassLoader loader, String module) throws IOException {
        Set<String> roots = new TreeSet<>();
        String name = MODULES + module + ".properties";
        for (URL url : Collections.list(loader.getResources(name))) {
            roots.add(root(url, name));
        }
        return roots;
    }

    /** The module's sole accepted baseline resource, or {@code null} when absent. */
    public static URL find(ClassLoader loader, String module, Set<String> roots) throws IOException {
        String name = BoundaryBaseline.resource(module);
        URL accepted = null;
        for (URL url : Collections.list(loader.getResources(name))) {
            String resourceRoot = root(url, name);
            if (!BaselineRoots.accepts(roots.contains(resourceRoot), resourceRoot.startsWith("file:"),
                    () -> hasDescriptors(resourceRoot))) {
                throw new TopolithException(new Diagnostic(TopolithCode.TL0030,
                        "Baseline '" + name + "' at " + url + " is not in the descriptor root of module '" + module
                                + "' (" + String.join(", ", roots) + ") or in a directory root without a module "
                                + "descriptor.",
                        "Remove the copy, or regenerate it in the module's own build with "
                                + "TopolithBaseline.generate(...)."));
            }
            if (accepted != null) {
                throw new TopolithException(new Diagnostic(TopolithCode.TL0030,
                        "Baseline '" + name + "' of module '" + module + "' exists twice: " + accepted
                                + " and " + url + ".",
                        "Keep one copy; startup never merges baselines."));
            }
            accepted = url;
        }
        return accepted;
    }

    private static String root(URL url, String resourcePath) {
        String source = url.toExternalForm();
        int at = source.lastIndexOf(resourcePath);
        return at < 0 ? source : source.substring(0, at);
    }

    private static boolean hasDescriptors(String root) {
        try {
            Path modules = Path.of(new URI(root)).resolve(MODULES);
            if (!Files.isDirectory(modules)) {
                return false;
            }
            try (var files = Files.list(modules)) {
                return files.anyMatch(file -> file.getFileName().toString().endsWith(".properties"));
            }
        } catch (URISyntaxException | IOException e) {
            throw new IllegalStateException("Cannot inspect class-path root " + root, e);
        }
    }
}
