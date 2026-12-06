package example;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PlainTest {
    @Test
    void propertiesReachThePlainFork() throws Exception {
        check("plain");
        if (Boolean.getBoolean("fixture.crash")) { System.exit(17); }
    }

    static void check(String type) throws Exception {
        assertTrue(Boolean.getBoolean("topolith.test.record-calls"));
        String id = System.getProperty("topolith.test.record-calls.run-id");
        assertNotNull(id);
        assertFalse(id.isBlank());
        Path root = Path.of(System.getProperty("topolith.test.record-calls.directory"));
        assertTrue(root.isAbsolute());
        assertEquals(root.normalize(), root);
        assertTrue(Files.isRegularFile(root.resolve("runs").resolve(id).resolve("claim.json")));
        var properties = new Properties();
        properties.setProperty("id", id);
        properties.setProperty("directory", root.toString());
        properties.setProperty("pid", Long.toString(ProcessHandle.current().pid()));
        properties.setProperty("fork", System.getProperty("fixture.fork"));
        try (var out = Files.newOutputStream(Path.of(System.getProperty("fixture.output"), type + ".properties"))) {
            properties.store(out, null);
        }
    }
}
