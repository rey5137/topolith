package io.github.rey5137.topolith.spring.boot;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URL;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.spring.boot.internal.RecordedTopology;
import org.springframework.core.io.UrlResource;

/** Gives the environment post-processor the AOT inventory before bean factory initialization. */
record NativeModuleConfiguration(List<String> modules, Map<String, Map<String, String>> candidates) {
    // Boot's Maven test AOT goal copies only this generated resource tree to the test classpath.
    // The manifest has no extension, so it does not match GraalVM's native-image.properties or JSON config names.
    static final String MANIFEST = "META-INF/native-image/io.github.rey5137/topolith/aot-module-configuration";

    static byte[] write(ClassLoader loader, Iterable<ModuleDescriptor> modules, RecordedTopology recorded,
            String mainRoot) {
        var config = recorded.moduleConfig();
        try (var bytes = new ByteArrayOutputStream(); var output = new DataOutputStream(bytes)) {
            output.writeInt(config.presence().size());
            for (String id : new TreeSet<>(config.presence().keySet())) {
                output.writeUTF(id);
            }
            var active = ModuleConfiguration.inHostOrder(modules, recorded.modes());
            output.writeInt(active.size());
            for (ModuleDescriptor module : active) {
                output.writeUTF(module.id());
                List<String> paths = config.candidates().get(module.id());
                output.writeInt(paths.size());
                String root = ModuleConfiguration.root(module, mainRoot);
                for (String path : paths) {
                    UrlResource resource = ModuleConfiguration.resource(loader, root, path);
                    if (resource == null) {
                        throw new IOException("Module configuration was removed during AOT processing: " + path);
                    }
                    output.writeUTF(path);
                    output.writeUTF(digest(resource));
                }
            }
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot record native module configuration", e);
        }
    }

    static NativeModuleConfiguration read(ClassLoader loader) {
        try (var resource = loader.getResourceAsStream(MANIFEST)) {
            if (resource == null) {
                return new NativeModuleConfiguration(List.of(), Map.of());
            }
            var input = new DataInputStream(resource);
            List<String> modules = new ArrayList<>();
            int size = input.readInt();
            for (int index = 0; index < size; index++) {
                modules.add(input.readUTF());
            }
            Map<String, Map<String, String>> candidates = new LinkedHashMap<>();
            int active = input.readInt();
            for (int index = 0; index < active; index++) {
                String id = input.readUTF();
                Map<String, String> paths = new TreeMap<>();
                int count = input.readInt();
                for (int file = 0; file < count; file++) {
                    paths.put(input.readUTF(), input.readUTF());
                }
                candidates.put(id, paths);
            }
            return new NativeModuleConfiguration(modules, candidates);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read native module configuration", e);
        }
    }

    static UrlResource resource(ClassLoader loader, String path, String expected) throws IOException {
        if (expected != null) {
            // Native resource URLs no longer identify the descriptor's original JAR.
            for (URL url : Collections.list(loader.getResources(path))) {
                var resource = new UrlResource(url);
                if (expected.equals(digest(resource))) {
                    return resource;
                }
            }
        }
        return null;
    }

    private static String digest(UrlResource resource) throws IOException {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(resource.getContentAsByteArray()));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
