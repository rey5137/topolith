package io.github.rey5137.topolith.spring.test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Atomic publication and invalidation of one class run's D-227 evidence. */
final class ModuleCallEvidenceFile {
    private final Path file;
    private final Path temporary;

    ModuleCallEvidenceFile(Path directory, String className) {
        file = directory.resolve(className + ".jsonl");
        temporary = file.resolveSibling(file.getFileName() + ".tmp");
    }

    void invalidate() {
        try {
            Files.deleteIfExists(temporary);
            Files.deleteIfExists(file);
        } catch (IOException failure) { throw failed(failure); }
    }

    void publish(String jsonl) {
        try {
            try {
                Files.createDirectories(file.getParent());
                Files.writeString(temporary, jsonl, StandardCharsets.UTF_8);
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temporary);
            }
        } catch (IOException failure) { throw failed(failure); }
    }

    private IllegalStateException failed(IOException failure) {
        return new IllegalStateException("Cannot write call evidence " + file, failure);
    }
}
