package io.github.rey5137.topolith.spring.cloud.gateway;

import java.util.Set;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import io.github.rey5137.topolith.core.Incubating;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Configuration;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static org.junit.jupiter.api.Assertions.*;

/** The gateway part of INV-7 lives downstream of spring-test, which supplies the placement helper. */
class GatewayLayeringTest {
    private static final String BASE = "io.github.rey5137.topolith.spring.cloud.gateway";

    @Test
    void ac_build_15_gateway_public_types_carry_incubating() {
        var imported = new ClassFileImporter().withImportOption(new ImportOption.DoNotIncludeTests())
                .importPackages(BASE);
        classes().that().areTopLevelClasses().and().haveModifier(JavaModifier.PUBLIC)
                .should().beAnnotatedWith(Incubating.class).allowEmptyShould(false).check(imported);
    }

    @Test
    void ac_build_03_gateway_production_obeys_the_layering_rules() {
        var classes = new ClassFileImporter().withImportOption(new ImportOption.DoNotIncludeTests())
                .importPackages(BASE);
        assertTrue(classes.contain(BASE + ".package-info"));
        for (JavaClass type : classes) {
            String owner = type.getName().substring(BASE.length() + 1).split("\\$")[0];
            for (var dependency : type.getDirectDependenciesFromSelf()) {
                String target = dependency.getTargetClass().getPackageName();
                assertFalse(target.startsWith("org.springframework.modulith."), dependency.getDescription());
                assertFalse(target.startsWith("org.springframework.security."), dependency.getDescription());
                if (target.startsWith("io.micrometer.observation.")) {
                    assertTrue(Set.of("InternalGatewayTarget", "TopolithGatewayAutoConfiguration").contains(owner),
                            dependency.getDescription());
                }
                if (target.startsWith("jakarta.servlet.")) {
                    assertTrue(Set.of("HttpGatewayTarget", "InternalGatewayTarget", "TargetRequest",
                            "CapturedResponse", "BodyLimit", "GatewayBypass", "GatewayRuntimeHints").contains(owner),
                            dependency.getDescription());
                }
            }
            boolean integration = type.getDirectDependenciesFromSelf().stream().anyMatch(dependency ->
                    dependency.getTargetClass().getPackageName().startsWith("org.springframework.cloud."));
            if (integration && type.isMetaAnnotatedWith(Configuration.class)) {
                assertTrue(guarded(type), type.getName() + " is not guarded");
            }
        }
    }

    private static boolean guarded(JavaClass type) {
        if (type.isAnnotatedWith(ConditionalOnClass.class)) { return true; }
        return type.getEnclosingClass().map(GatewayLayeringTest::guarded).orElse(false);
    }
}
