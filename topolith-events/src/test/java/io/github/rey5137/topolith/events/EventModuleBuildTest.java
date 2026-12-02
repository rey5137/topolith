package io.github.rey5137.topolith.events;

import java.nio.file.Path;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPathFactory;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.context.annotation.ImportCandidates;

import static org.assertj.core.api.Assertions.assertThat;

class EventModuleBuildTest {
    @Test void ac_build_26_reactor_and_bom_include_events() throws Exception {
        assertThat(value("../pom.xml", "/project/modules/module[text()='topolith-events']"))
                .isEqualTo("topolith-events");
        assertThat(value("../topolith-bom/pom.xml", "/project/dependencyManagement/dependencies/dependency"
                + "[artifactId='topolith-events']/version")).isEqualTo("${project.version}");
    }

    @Test void ac_build_26_integrations_remain_optional() throws Exception {
        for (String dependency : new String[] {"spring-modulith-events-api", "spring-modulith-events-core",
                "spring-kafka", "spring-rabbit"}) {
            assertThat(value("pom.xml", "/project/dependencies/dependency[artifactId='" + dependency + "']/optional"))
                    .as(dependency).isEqualTo("true");
        }
    }

    @Test void ac_build_27_all_adapter_configurations_are_discoverable() {
        assertThat(ImportCandidates.load(AutoConfiguration.class, getClass().getClassLoader()).getCandidates())
                .contains(TopolithModulithAutoConfiguration.class.getName(),
                        TopolithEventRegistryAutoConfiguration.class.getName(),
                        TopolithKafkaAutoConfiguration.class.getName(), TopolithAmqpAutoConfiguration.class.getName());
    }

    private static String value(String file, String expression) throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        var document = factory.newDocumentBuilder().parse(Path.of(file).toFile());
        return XPathFactory.newInstance().newXPath().evaluate(expression, document);
    }
}
