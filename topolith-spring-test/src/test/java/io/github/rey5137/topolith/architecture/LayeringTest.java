package io.github.rey5137.topolith.architecture;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import com.tngtech.archunit.lang.EvaluationResult;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LayeringTest {
    private static final String BASE = "io.github.rey5137.topolith";
    private static final String[] OPTIONAL = {BASE + ".spring.cloud..", BASE + ".events.."};

    // INV-7: allow the JDK's StAX API specifically, since not every javax package belongs to the JDK.
    private static final ArchRule CORE = classes().that()
            .resideInAnyPackage(BASE + ".core..", BASE + ".annotation..", BASE + ".contract..")
            .should().onlyDependOnClassesThat()
            .resideInAnyPackage("java..", "jdk..", "javax.xml.stream..",
                    BASE + ".core..", BASE + ".annotation..", BASE + ".contract..")
            .allowEmptyShould(true);
    private static final ArchRule SPRING = noClasses().that()
            .resideInAPackage(BASE + "..")
            .and().resideOutsideOfPackages(BASE + ".spring..", BASE + ".events..")
            .should().dependOnClassesThat().resideInAPackage("org.springframework..")
            .allowEmptyShould(true);
    private static final ArchRule OPTIONAL_ONLY = noClasses().that().resideOutsideOfPackage(BASE + ".spring.cloud..")
            .should().dependOnClassesThat().resideInAPackage("org.springframework.cloud..").allowEmptyShould(true);
    // R-BUILD-02, D-147: SCG Server MVC only in the gateway module's base package and its subpackages
    private static final ArchRule SCG_CONFINED = noClasses().that()
            .resideOutsideOfPackage(BASE + ".spring.cloud.gateway..")
            .should().dependOnClassesThat().resideInAPackage("org.springframework.cloud.gateway..")
            .allowEmptyShould(true);
    private static final ArchRule MODULITH_ONLY = noClasses().that().resideOutsideOfPackage(BASE + ".events..")
            .should().dependOnClassesThat()
            .resideInAPackage("org.springframework.modulith..").allowEmptyShould(true);
    private static final ArchRule KAFKA_ONLY = noClasses().that().resideOutsideOfPackage(BASE + ".events..")
            .should().dependOnClassesThat().resideInAPackage("org.springframework.kafka..").allowEmptyShould(true);
    // D-207: the Cloud Stream module's Rabbit binder check also uses spring-amqp, loaded only with that binder.
    private static final ArchRule AMQP_ONLY = noClasses().that()
            .resideOutsideOfPackages(BASE + ".events..", BASE + ".spring.cloud..")
            .should().dependOnClassesThat().resideInAPackage("org.springframework.amqp..").allowEmptyShould(true);
    // D-109 / R-BUILD-02: the internal seam is shared by Spring integrations, including optional event adapters.
    private static final ArchRule INTERNAL_SEAM = noClasses().that().resideOutsideOfPackages(
            BASE + ".spring.boot..", BASE + ".spring.test..", BASE + ".spring.cloud..", BASE + ".events..")
            .should().dependOnClassesThat().resideInAPackage(BASE + ".spring.boot.internal..")
            .allowEmptyShould(true);
    // INV-7: each optional library stays in the classes that are guarded against its absence (R-EXT-11, R-EXT-12,
    // R-EXT-13). A nested class counts as its top-level class.
    private static final String SPRING_BOOT = BASE + ".spring.boot.";
    private static final ArchRule SECURITY_CONFINED = confined("org.springframework.security..",
            SPRING_BOOT + "AudienceRequestMatcher", SPRING_BOOT + "BearerToken", SPRING_BOOT + "ClientCredentialsHook",
            SPRING_BOOT + "ExposedRequestMatcher",
            SPRING_BOOT + "SessionRelay", SPRING_BOOT + "UnauthenticatedRelay");
    private static final ArchRule OBSERVATION_CONFINED = confined("io.micrometer.observation..",
            SPRING_BOOT + "ModuleCallObserver", SPRING_BOOT + "observation.ModuleCallContext",
            SPRING_BOOT + "observation.ModuleCallObservationConvention",
            SPRING_BOOT + "observation.DefaultModuleCallObservationConvention",
            SPRING_BOOT + "internal.CurrentModuleCall",
            BASE + ".spring.test.ModuleCallRecorder",
            BASE + ".spring.test.RestClientSerializer", BASE + ".spring.cloud.gateway.InternalGatewayTarget",
            BASE + ".spring.cloud.gateway.TopolithGatewayAutoConfiguration");
    private static final ArchRule SERVLET_CONFINED = confined("jakarta.servlet..",
            SPRING_BOOT + "AudienceRequestMatcher", SPRING_BOOT + "ContextRoute", SPRING_BOOT + "ExposedRequestMatcher",
            SPRING_BOOT + "ExposureConfiguration",
            SPRING_BOOT + "ModuleExceptionResolver", SPRING_BOOT + "RouteMark", SPRING_BOOT + "SessionRelay",
            SPRING_BOOT + "UnauthenticatedRelay", BASE + ".spring.cloud.gateway.HttpGatewayTarget",
            BASE + ".spring.cloud.gateway.InternalGatewayTarget", BASE + ".spring.cloud.gateway.TargetRequest",
            BASE + ".spring.cloud.gateway.CapturedResponse", BASE + ".spring.cloud.gateway.BodyLimit",
            BASE + ".spring.cloud.gateway.GatewayBypass", SPRING_BOOT + "internal.DispatcherServletMapping",
            BASE + ".spring.test.RecordingServletFilter", BASE + ".spring.test.RecordingMockMvc",
            BASE + ".spring.test.StatementAttribution");
    private static final ArchRule GUARDED = classes().that().resideInAnyPackage(OPTIONAL)
            .and(new com.tngtech.archunit.base.DescribedPredicate<com.tngtech.archunit.core.domain.JavaClass>(
                    "depend on an integration and are Spring configurations") {
                @Override public boolean test(com.tngtech.archunit.core.domain.JavaClass type) {
                    boolean integration = type.getDirectDependenciesFromSelf().stream().anyMatch(dependency -> {
                        String name = dependency.getTargetClass().getPackageName();
                        return name.startsWith("org.springframework.cloud.")
                                || name.startsWith("org.springframework.modulith.")
                                || name.startsWith("org.springframework.kafka.")
                                || name.startsWith("org.springframework.amqp.");
                    });
                    return integration
                            && type.isMetaAnnotatedWith(org.springframework.context.annotation.Configuration.class);
                }
            })
            .should(new ArchCondition<JavaClass>("be guarded by ConditionalOnClass") {
                @Override public void check(JavaClass type, ConditionEvents events) {
                    JavaClass current = type;
                    boolean guarded = false;
                    while (current != null) {
                        if (current.isAnnotatedWith(
                                org.springframework.boot.autoconfigure.condition.ConditionalOnClass.class)) {
                            guarded = true;
                            break;
                        }
                        current = current.getEnclosingClass().orElse(null);
                    }
                    events.add(new SimpleConditionEvent(type, guarded, type.getName() + " is not guarded"));
                }
            })
            .allowEmptyShould(true);

    private JavaClasses production() {
        return new ClassFileImporter().withImportOption(new ImportOption.DoNotIncludeTests()).importPackages(BASE);
    }

    @Test void ac_build_03_core_uses_only_jdk() { CORE.check(production()); }
    @Test void ac_build_04_spring_stays_in_spring_modules() { SPRING.check(production()); }
    @Test void ac_build_05_integrations_stay_in_optional_modules() {
        OPTIONAL_ONLY.check(production());
        MODULITH_ONLY.check(production());
    }
    @Test void ac_build_05_security_micrometer_and_servlet_stay_in_guarded_classes() {
        SECURITY_CONFINED.check(production());
        OBSERVATION_CONFINED.check(production());
        SERVLET_CONFINED.check(production());
    }
    @Test void ac_build_19_gateway_stays_in_gateway_package() { SCG_CONFINED.check(production()); }
    @Test void ac_build_19_fails_on_gateway_import_elsewhere() {
        assertViolation(SCG_CONFINED, BASE + ".spring.cloud.badgateway", "BadGateway");
        assertViolation(SCG_CONFINED, BASE + ".other.badgateway", "BadGateway");
    }
    @Test void ac_build_19_permits_gateway_subpackages() {
        JavaClasses good = fixture(BASE + ".spring.cloud.gateway.goodfixture");
        assertTrue(good.get(BASE + ".spring.cloud.gateway.goodfixture.nested.GoodGateway")
                .getDirectDependenciesFromSelf().stream().anyMatch(dependency -> dependency.getTargetClass()
                        .getPackageName().startsWith("org.springframework.cloud.gateway.")));
        assertFalse(SCG_CONFINED.evaluate(good).hasViolation());
    }
    @Test void ac_build_17_internal_seam_stays_in_spring_artifacts() { INTERNAL_SEAM.check(production()); }
    @Test void ac_build_17_fails_on_bad_internal_fixture() {
        assertViolation(INTERNAL_SEAM, BASE + ".other.badinternal", "BadInternal");
    }
    @Test void ac_build_06_optional_configurations_are_guarded() { GUARDED.check(production()); }
    @Test void ac_build_03_fails_on_bad_fixture() {
        assertViolation(CORE, BASE + ".core.bad", "BadCore");
    }

    @Test void ac_build_03_fails_on_bad_annotation_fixture() {
        assertViolation(CORE, BASE + ".annotation.bad", "BadAnnotation");
    }

    @Test void ac_build_04_fails_on_bad_fixture() {
        assertViolation(SPRING, BASE + ".processor.bad", "BadProcessor");
        assertViolation(SPRING, BASE + ".core.bad", "BadCore");
    }

    @Test void ac_build_05_fails_on_bad_cloud_fixture() {
        assertViolation(OPTIONAL_ONLY, BASE + ".spring.boot.badcloud", "BadCloud");
    }

    @Test void ac_build_05_fails_on_bad_modulith_fixture() {
        assertViolation(MODULITH_ONLY, BASE + ".spring.boot.badmodulith", "BadModulith");
    }

    @Test void ac_build_27_events_module_allows_guarded_integrations() {
        JavaClasses good = fixture(BASE + ".events.good");
        SPRING.check(good);
        MODULITH_ONLY.check(good);
        KAFKA_ONLY.check(good);
        AMQP_ONLY.check(good);
        GUARDED.allowEmptyShould(false).check(good);
        for (String library : new String[] {"modulith", "kafka", "amqp"}) {
            assertTrue(good.stream().flatMap(type -> type.getDirectDependenciesFromSelf().stream())
                    .anyMatch(dependency -> dependency.getTargetClass().getPackageName()
                            .startsWith("org.springframework." + library + ".")), library);
        }
    }

    @Test void ac_build_27_broker_fixtures_do_not_load_broker_registrars() {
        for (String registrar : new String[] {"org/springframework/kafka/aot/KafkaRuntimeHints.class",
                "org/springframework/amqp/rabbit/aot/RabbitRuntimeHints.class"}) {
            assertNull(getClass().getClassLoader().getResource(registrar), registrar);
        }
    }

    @Test void ac_build_27_production_event_integrations_are_confined_and_guarded() {
        JavaClasses classes = production();
        MODULITH_ONLY.check(classes);
        KAFKA_ONLY.check(classes);
        AMQP_ONLY.check(classes);
        GUARDED.check(classes);
        for (String adapter : new String[] {"Modulith", "Kafka", "Amqp"}) {
            assertTrue(classes.contain(BASE + ".events.Topolith" + adapter + "AutoConfiguration"), adapter);
        }
    }

    @Test void ac_build_27_rejects_event_integrations_in_other_modules() {
        for (String module : new String[] {"spring.boot", "spring.cloud"}) {
            String packageName = BASE + "." + module + ".badevents";
            assertViolation(MODULITH_ONLY, packageName, "BadEvents");
            assertViolation(KAFKA_ONLY, packageName, "BadEvents");
            if (module.equals("spring.boot")) { assertViolation(AMQP_ONLY, packageName, "BadEvents"); }
        }
        // D-207: spring.cloud may use spring-amqp, so its fixture passes the AMQP rule.
        JavaClasses cloud = fixture(BASE + ".spring.cloud.badevents");
        assertTrue(noClasses().should().dependOnClassesThat().resideInAPackage("org.springframework.amqp..")
                .evaluate(cloud).hasViolation());
        assertFalse(AMQP_ONLY.evaluate(cloud).hasViolation());
    }

    @Test void ac_build_27_rejects_unguarded_event_configurations() {
        EvaluationResult result = GUARDED.allowEmptyShould(false).evaluate(fixture(BASE + ".events.bad"));
        assertTrue(result.hasViolation());
        for (String library : new String[] {"Modulith", "Kafka", "Amqp"}) {
            assertTrue(result.getFailureReport().toString().contains("Bad" + library + "Configuration"), library);
        }
    }

    @Test void ac_build_27_events_module_does_not_allow_cloud_imports() {
        assertViolation(OPTIONAL_ONLY, BASE + ".events.badcloud", "BadCloud");
    }

    @Test void ac_build_06_fails_on_bad_fixture() {
        assertViolation(GUARDED, BASE + ".spring.cloud.bad", "BadConfiguration");
    }

    @Test void ac_build_06_passes_on_guarded_fixture() {
        assertFalse(GUARDED.allowEmptyShould(false).evaluate(fixture(BASE + ".spring.cloud.good")).hasViolation());
    }

    // Gateway production is checked downstream in GatewayLayeringTest, avoiding a test dependency cycle.
    @Test void ac_build_03_production_import_covers_upstream_modules() {
        JavaClasses classes = production();
        for (String module : new String[] {"core", "processor", "spring.boot", "spring.cloud", "spring.test",
                "events"}) {
            assertTrue(classes.contain(BASE + "." + module + ".package-info"), module);
        }
    }

    @Test void ac_build_04_fails_on_other_bad_fixture() {
        assertViolation(SPRING, BASE + ".other.bad", "BadOther");
    }

    @Test void ac_build_06_fails_on_composed_configuration() {
        assertViolation(GUARDED, BASE + ".spring.cloud.composed", "ComposedConfiguration");
    }

    @Test void ac_build_06_passes_when_enclosing_configuration_is_guarded() {
        assertFalse(GUARDED.allowEmptyShould(false).evaluate(fixture(BASE + ".spring.cloud.nested")).hasViolation());
    }

    @Test void ac_build_03_to_06_production_excludes_fixtures() {
        JavaClasses classes = production();
        for (String name : new String[] {"core.bad.BadCore", "annotation.bad.BadAnnotation",
                "processor.bad.BadProcessor", "spring.boot.badcloud.BadCloud", "spring.boot.badmodulith.BadModulith",
                "spring.cloud.bad.BadConfiguration", "spring.cloud.good.GoodConfiguration", "other.bad.BadOther",
                "other.badinternal.BadInternal", "spring.cloud.badgateway.BadGateway", "other.badgateway.BadGateway",
                "spring.cloud.gateway.goodfixture.nested.GoodGateway",
                "spring.cloud.composed.ComposedConfiguration",
                "spring.boot.badevents.BadEvents", "spring.cloud.badevents.BadEvents", "events.badcloud.BadCloud",
                "events.good.GoodModulithConfiguration", "events.good.GoodKafkaConfiguration",
                "events.good.GoodAmqpConfiguration", "events.bad.BadModulithConfiguration",
                "events.bad.BadKafkaConfiguration", "events.bad.BadAmqpConfiguration",
                "spring.cloud.nested.GuardedOuter$NestedConfiguration"}) {
            assertFalse(classes.contain(BASE + "." + name), name);
        }
    }

    private static ArchRule confined(String library, String... allowed) {
        return noClasses().that(new com.tngtech.archunit.base.DescribedPredicate<JavaClass>(
                "are not one of " + String.join(", ", allowed)) {
            @Override public boolean test(JavaClass type) {
                String outer = type.getName().split("\\$")[0];
                return !java.util.Arrays.asList(allowed).contains(outer);
            }
        }).should().dependOnClassesThat().resideInAPackage(library).allowEmptyShould(true);
    }

    private JavaClasses fixture(String packageName) {
        return new ClassFileImporter().importPackages(packageName);
    }

    private void assertViolation(ArchRule rule, String packageName, String fixtureName) {
        EvaluationResult result = rule.evaluate(fixture(packageName));
        assertTrue(result.hasViolation());
        assertTrue(result.getFailureReport().toString().contains(fixtureName));
    }
}
