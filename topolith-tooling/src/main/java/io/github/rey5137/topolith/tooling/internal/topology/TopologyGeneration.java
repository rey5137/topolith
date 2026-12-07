package io.github.rey5137.topolith.tooling.internal.topology;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

import io.github.rey5137.topolith.core.Diagnostic;
import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.core.Mode;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.core.TopolithException;
import io.github.rey5137.topolith.tooling.internal.ClassPathModel;

/** Selected-host checks and repeatable topology resource generation (R-TOPO-02, R-TOPO-03). */
@Incubating
public final class TopologyGeneration {
    private TopologyGeneration() { }

    public static Path write(TopologyFile topology, String deployable, ClassPathModel classPath, Path outputDirectory)
            throws IOException {
        return write(topology, deployable, classPath, outputDirectory, null);
    }

    /** Also generates Kubernetes and Helm output beneath the optional Topolith build directory. */
    public static Path write(TopologyFile topology, String deployable, ClassPathModel classPath, Path outputDirectory,
            Path topolithDirectory) throws IOException {
        check(topology, deployable, classPath);
        var properties = new TreeMap<>(topology.resolvedProperties(deployable));
        properties.put("topolith.topology.deployable", deployable);
        properties.put("topolith.topology.sha256", sha256(Files.readAllBytes(topology.file())));
        if (topolithDirectory != null) {
            KubernetesOutput.write(topology, deployable, topolithDirectory);
        }
        var contents = new StringBuilder();
        properties.forEach((key, value) -> contents.append(escape(key)).append('=')
                .append(escape(value)).append('\n'));
        Path output = outputDirectory.resolve("META-INF/topolith/topology.properties");
        writeFile(output, contents.toString(), StandardCharsets.US_ASCII);
        return output;
    }

    /** Whether Kubernetes output could have been written for this deployable name (D-252). */
    public static boolean canHaveKubernetesOutput(String deployable) {
        return KubernetesOutput.validDeployableName(deployable);
    }

    static void writeFile(Path output, String contents, Charset charset) throws IOException {
        Files.createDirectories(output.getParent());
        Path temporary = Files.createTempFile(output.getParent(), "topology-", ".tmp");
        try {
            Files.writeString(temporary, contents, charset);
            Files.move(temporary, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void check(TopologyFile topology, String deployable, ClassPathModel classPath) {
        var selected = topology.deployable(deployable).modules();
        var implementations = new TreeMap<String, ModuleDescriptor>();
        classPath.modules().forEach(module -> implementations.put(module.id(), module));
        var known = new TreeSet<>(implementations.keySet());
        classPath.apis().forEach(api -> known.add(api.id()));
        var failures = new ArrayList<Diagnostic>();
        for (String id : known) {
            if (!selected.containsKey(id)) {
                failures.add(problem(topology, deployable, id, TopolithCode.TL0086,
                        "known module is missing from the selected modules map.",
                        "List module '" + id + "' with an explicit mode, including none when unused."));
            }
        }
        for (var entry : new TreeMap<>(selected).entrySet()) {
            String id = entry.getKey();
            Mode mode = entry.getValue().mode();
            ModuleDescriptor implementation = implementations.get(id);
            if (!known.contains(id)) {
                failures.add(problem(topology, deployable, id, TopolithCode.TL0087,
                        "listed module has neither a module nor an API descriptor on this host's class path.",
                        "Correct module '" + id + "' or add its descriptor artifact to this host."));
            } else if ((mode == Mode.INTERNAL || mode == Mode.LOOPBACK) && implementation == null) {
                failures.add(problem(topology, deployable, id, TopolithCode.TL0087,
                        "mode '" + mode.id() + "' requires a module descriptor; only an API descriptor is present.",
                        "Add the implementation artifact for module '" + id + "' to this host."));
            }
            if (mode == Mode.INTERNAL && implementation != null) {
                checkRequires(topology, deployable, selected, implementation, failures);
            }
        }
        if (!failures.isEmpty()) throw new TopolithException(failures);
    }

    private static void checkRequires(TopologyFile topology, String deployable,
                                      Map<String, TopologyFile.Module> selected, ModuleDescriptor module,
                                      List<Diagnostic> failures) {
        for (String required : new TreeSet<>(module.requires())) {
            if (selected.containsKey(required) && selected.get(required).mode() == Mode.NONE) {
                failures.add(problem(topology, deployable, module.id(), TopolithCode.TL0089,
                        "internal module requires module '" + required + "', whose selected mode is none.",
                        "Enable required module '" + required + "' in deployable '" + deployable
                                + "' or remove the dependency from module '" + module.id() + "'."));
            }
        }
    }

    private static Diagnostic problem(TopologyFile topology, String deployable, String module, TopolithCode code,
                                       String description, String action) {
        return new Diagnostic(code, "Topology file '" + topology.file() + "', deployable '" + deployable
                + "', module '" + module + "': " + description, action);
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required by the JDK", impossible);
        }
    }

    private static String escape(String value) {
        var escaped = new StringBuilder();
        for (char character : value.toCharArray()) {
            switch (character) {
                case '\\', ' ', '=', ':', '#', '!' -> escaped.append('\\').append(character);
                case '\t' -> escaped.append("\\t");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\f' -> escaped.append("\\f");
                default -> {
                    if (character < 0x20 || character > 0x7e) {
                        escaped.append(String.format("\\u%04x", (int) character));
                    } else {
                        escaped.append(character);
                    }
                }
            }
        }
        return escaped.toString();
    }
}
