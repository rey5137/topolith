package io.github.rey5137.topolith.maven;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPathFactory;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class VerifyMojoTest {
    @Test
    void ac_build_20_verify_goal_is_bound_to_verify() throws Exception {
        try (var stream = VerifyMojo.class.getResourceAsStream("/META-INF/maven/plugin.xml")) {
            assertNotNull(stream);
            var factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            var descriptor = factory.newDocumentBuilder().parse(stream);
            var xpath = XPathFactory.newInstance().newXPath();
            assertEquals("topolith", xpath.evaluate("/plugin/goalPrefix", descriptor));
            assertEquals("5", xpath.evaluate("count(/plugin/mojos/mojo)", descriptor));
            assertEquals("initialize",
                    xpath.evaluate("/plugin/mojos/mojo[goal='prepare-recording']/phase", descriptor));
            assertEquals("verify", xpath.evaluate("/plugin/mojos/mojo[goal='finalize-recording']/phase", descriptor));
            var goal = "/plugin/mojos/mojo[goal='verify']/";
            assertEquals("verify", xpath.evaluate(goal + "phase", descriptor));
            assertEquals(VerifyMojo.class.getName(), xpath.evaluate(goal + "implementation", descriptor));
            assertEquals("true", xpath.evaluate(goal + "threadSafe", descriptor));
        }
    }
}
