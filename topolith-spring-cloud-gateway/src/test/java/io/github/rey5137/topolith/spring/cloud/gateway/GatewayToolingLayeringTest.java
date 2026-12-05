package io.github.rey5137.topolith.spring.cloud.gateway;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import org.junit.jupiter.api.Test;

import io.github.rey5137.topolith.spring.cloud.gateway.badtooling.BadTooling;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GatewayToolingLayeringTest {
    private static final ArchRule NO_TOOLING = noClasses().should().dependOnClassesThat()
            .resideInAPackage("io.github.rey5137.topolith.tooling..");

    @Test
    void ac_build_30_gateway_rule_rejects_tooling_dependency() {
        var result = NO_TOOLING.evaluate(new ClassFileImporter().importClasses(BadTooling.class));
        assertTrue(result.hasViolation());
        assertTrue(result.getFailureReport().toString().contains("ExtractionReport"));
    }

    @Test
    void ac_build_30_gateway_never_depends_on_tooling() {
        var types = new ClassFileImporter().withImportOption(new ImportOption.DoNotIncludeTests())
                .importPackages("io.github.rey5137.topolith.spring.cloud.gateway");
        assertFalse(types.isEmpty(), "Gateway bytecode must be checked");
        NO_TOOLING.check(types);
    }
}
