package io.github.rey5137.topolith.contract;

import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPathFactory;
import javax.xml.xpath.XPathNodes;

import io.github.rey5137.topolith.spring.boot.EventTransport;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.type.classreading.CachingMetadataReaderFactory;
import org.springframework.core.type.filter.AssignableTypeFilter;
import org.springframework.util.ResourceUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EventTransportContractTest {
    private static final String ROOT = "io.github.rey5137.topolith.";
    private static final Set<String> COVERED = Set.of(
            // CloudStreamTransportContractTest
            ROOT + "events.TopolithKafkaAutoConfiguration$KafkaTransport",
            ROOT + "events.TopolithAmqpAutoConfiguration$AmqpTransport",
            ROOT + "spring.cloud.TopolithStreamAutoConfiguration$StreamTransport",
            // InMemoryEventTransportTest
            ROOT + "spring.test.InMemoryEventTransport");
    private static final Map<String, String> EXCEPTIONS = Map.of(
            ROOT + "spring.test.StubEventTransport", "Records requests without delivering events (D-201).");

    @Test
    void ac_evt_44_every_transport_has_a_delivery_contract_or_a_reason_for_exclusion() throws Exception {
        var resolver = new PathMatchingResourcePatternResolver();
        var readers = new CachingMetadataReaderFactory(resolver);
        var transport = new AssignableTypeFilter(EventTransport.class);
        var scanned = new TreeSet<Path>();
        var implementations = new TreeSet<String>();
        for (var resource : resolver.getResources("classpath*:io/github/rey5137/topolith/**/*.class")) {
            if (resource.getURL().getPath().contains("/test-classes/")) { continue; }
            var source = ResourceUtils.extractJarFileURL(resource.getURL());
            scanned.add(Path.of(source.toURI()));
            var reader = readers.getMetadataReader(resource);
            if (!reader.getClassMetadata().isInterface() && transport.match(reader, readers)) {
                implementations.add(reader.getClassMetadata().getClassName());
            }
        }
        var missing = publishedAdapterModules();
        missing.removeIf(module -> scanned.stream().anyMatch(path -> path.startsWith(module.resolve("target"))));
        assertTrue(missing.isEmpty(), "Missing from the transport contract scan: " + missing);
        assertTrue(EXCEPTIONS.values().stream().noneMatch(String::isBlank), "Every exception needs a reason");
        var listed = new TreeSet<>(COVERED);
        listed.addAll(EXCEPTIONS.keySet());
        assertEquals(listed, implementations, "Run the transport contract for new adapters and remove stale entries");
    }

    private static Set<Path> publishedAdapterModules() throws Exception {
        var root = Path.of("..").toAbsolutePath().normalize();
        var factory = DocumentBuilderFactory.newDefaultInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        var parser = factory.newDocumentBuilder();
        var xpath = XPathFactory.newDefaultInstance().newXPath();
        var reactor = parser.parse(root.resolve("pom.xml").toFile());
        var modules = new TreeSet<Path>();
        for (var entry : xpath.evaluateExpression("/project/modules/module", reactor, XPathNodes.class)) {
            var module = root.resolve(entry.getTextContent().trim());
            var pom = parser.parse(module.resolve("pom.xml").toFile());
            if (xpath.evaluateExpression("/project[not(properties/maven.deploy.skip='true')]"
                    + "/dependencies/dependency[artifactId='topolith-spring-boot' and not(scope='test')]",
                    pom, Boolean.class)) {
                modules.add(module);
            }
        }
        assertTrue(!modules.isEmpty(), "Expected published modules depending on topolith-spring-boot");
        return modules;
    }
}
