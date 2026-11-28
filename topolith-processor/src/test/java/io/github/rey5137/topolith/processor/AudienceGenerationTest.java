package io.github.rey5137.topolith.processor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AudienceGenerationTest {
    @TempDir
    Path work;

    private Map<String, String> spring() {
        Map<String, String> sources = new LinkedHashMap<>();
        sources.put("org/springframework/stereotype/Controller.java", """
                package org.springframework.stereotype;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME) @Target(ElementType.TYPE) public @interface Controller { }
                """);
        sources.put("org/springframework/web/bind/annotation/RequestMapping.java", """
                package org.springframework.web.bind.annotation;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME) @Target({ElementType.METHOD, ElementType.ANNOTATION_TYPE})
                public @interface RequestMapping { }
                """);
        sources.put("org/springframework/web/bind/annotation/GetMapping.java", """
                package org.springframework.web.bind.annotation;
                import java.lang.annotation.*;
                @RequestMapping @Retention(RetentionPolicy.RUNTIME)
                @Target({ElementType.METHOD, ElementType.ANNOTATION_TYPE}) public @interface GetMapping { }
                """);
        return sources;
    }

    private Javac.Result compile(Map<String, String> sources, Path... dependencies) throws IOException {
        List<Path> classpath = new java.util.ArrayList<>(List.of(Javac.core()));
        classpath.addAll(List.of(dependencies));
        return Javac.compile(work.resolve("module"), sources, classpath, Javac.VERSION);
    }

    @Test
    void ac_aud_24_records_effective_names_for_mapped_controller_methods() throws IOException {
        Map<String, String> sources = spring();
        sources.put("sample/package-info.java", """
                @io.github.rey5137.topolith.annotation.TopolithModule(id = "sample")
                @io.github.rey5137.topolith.contract.Audience("package")
                package sample;
                """);
        sources.put("sample/Controllers.java", """
                package sample;
                import io.github.rey5137.topolith.contract.Audience;
                import org.springframework.stereotype.Controller;
                import org.springframework.web.bind.annotation.GetMapping;
                import java.lang.annotation.*;
                @GetMapping @Retention(RetentionPolicy.RUNTIME) @Target(ElementType.METHOD) @interface CustomGet { }
                @Controller @Retention(RetentionPolicy.RUNTIME) @Target(ElementType.TYPE)
                @interface CustomController { }
                interface Routes { @GetMapping @Audience("interface") void inherited();
                    @GetMapping @Audience("overridden") void replaced(); }
                @Controller class PackageController { @GetMapping void route() { } }
                @CustomController @Audience("class") class ClassController implements Routes {
                    public void inherited() { }
                    @GetMapping void classRoute() { }
                    @Audience("own") public void replaced() { }
                    @CustomGet @Audience({"web", "mobile-2"}) void multi() { }
                    @GetMapping @Audience({}) void optedOut() { }
                    @Audience("not-a-handler") void helper() { }
                }
                @Audience("not-controller") class NotController { @GetMapping void route() { } }
                """);
        sources.put("other/Outside.java", """
                package other;
                @org.springframework.stereotype.Controller
                @io.github.rey5137.topolith.contract.Audience("outside")
                class Outside { @org.springframework.web.bind.annotation.GetMapping void route() { } }
                """);
        Javac.Result result = compile(sources);
        assertTrue(result.success(), result.errors());
        assertEquals(Set.of("class", "interface", "mobile-2", "own", "package", "web"),
                result.module("sample").audiences());
        assertTrue(Files.readString(result.file("META-INF/topolith/modules/sample.properties"))
                .contains("audiences=class,interface,mobile-2,own,package,web\n"));
    }

    @Test
    void ac_aud_24_interface_method_precedes_base_and_applies_to_inherited_handler() throws IOException {
        Map<String, String> sources = spring();
        sources.put("sample/package-info.java", """
                @io.github.rey5137.topolith.annotation.TopolithModule(id = "sample") package sample;
                """);
        sources.put("sample/Controllers.java", """
                package sample;
                import io.github.rey5137.topolith.contract.Audience;
                import org.springframework.stereotype.Controller;
                import org.springframework.web.bind.annotation.GetMapping;
                interface I {
                    @Audience("interface") void conflict(); @Audience("inherited") void inherited();
                    @Audience("interface-own") void declaredInBase();
                }
                class B {
                    @GetMapping @Audience("base") public void conflict() { }
                    @GetMapping public void inherited() { }
                    @GetMapping @Audience("base-own") public void declaredInBase() { }
                }
                @Controller class C extends B implements I { @Override public void conflict() { } }
                """);
        Javac.Result result = compile(sources);
        assertTrue(result.success(), result.errors());
        assertEquals(Set.of("interface", "inherited", "base-own"), result.module("sample").audiences());
    }

    @Test
    void ac_aud_01_nearest_declaration_replaces_class_and_package_names() throws IOException {
        Map<String, String> sources = spring();
        sources.put("sample/package-info.java", """
                @io.github.rey5137.topolith.annotation.TopolithModule(id = "sample")
                @io.github.rey5137.topolith.contract.Audience("package") package sample;
                """);
        sources.put("sample/Controller.java", """
                package sample;
                @org.springframework.stereotype.Controller
                @io.github.rey5137.topolith.contract.Audience("class") class Controller {
                    @org.springframework.web.bind.annotation.GetMapping
                    @io.github.rey5137.topolith.contract.Audience({"web", "web"}) void route() { }
                }
                """);
        Javac.Result result = compile(sources);
        assertTrue(result.success(), result.errors());
        assertEquals(Set.of("web"), result.module("sample").audiences());
    }

    @Test
    void ac_aud_24_module_with_contracts_records_audiences() throws IOException {
        Javac.Result api = Javac.compile(work.resolve("api"), Fixtures.api(Fixtures.API), List.of(Javac.core()),
                Javac.VERSION);
        assertTrue(api.success(), api.errors());
        Map<String, String> sources = spring();
        sources.putAll(Fixtures.module(Fixtures.MODULE));
        sources.put("com/acme/user/impl/Controller.java", """
                package com.acme.user.impl;
                @org.springframework.stereotype.Controller class Controller {
                    @org.springframework.web.bind.annotation.GetMapping
                    @io.github.rey5137.topolith.contract.Audience("web") void route() { }
                }
                """);
        Javac.Result result = compile(sources, api.output());
        assertTrue(result.success(), result.errors());
        assertEquals(Set.of("web"), result.module("user").audiences());
    }

    @Test
    void ac_aud_24_no_effective_names_omits_the_descriptor_key() throws IOException {
        Map<String, String> sources = spring();
        sources.put("sample/package-info.java", """
                @io.github.rey5137.topolith.annotation.TopolithModule(id = "sample")
                @io.github.rey5137.topolith.contract.Audience("package") package sample;
                """);
        sources.put("sample/Controller.java", """
                package sample;
                @org.springframework.stereotype.Controller class Controller {
                    @org.springframework.web.bind.annotation.GetMapping
                    @io.github.rey5137.topolith.contract.Audience({}) void route() { }
                }
                """);
        Javac.Result result = compile(sources);
        assertTrue(result.success(), result.errors());
        assertFalse(Files.readString(result.file("META-INF/topolith/modules/sample.properties"))
                .contains("audiences="));
    }

    @Test
    void ac_aud_24_invalid_effective_names_fail_compilation() throws IOException {
        Map<String, String> sources = spring();
        sources.put("sample/package-info.java", """
                @io.github.rey5137.topolith.annotation.TopolithModule(id = "sample") package sample;
                """);
        sources.put("sample/Controller.java", """
                package sample;
                @org.springframework.stereotype.Controller class Controller {
                    @org.springframework.web.bind.annotation.GetMapping
                    @io.github.rey5137.topolith.contract.Audience("Invalid") void route() { }
                }
                """);
        Javac.Result result = compile(sources);
        assertFalse(result.success());
        assertTrue(result.errors().contains("TL0050"), result.errors());
        assertTrue(result.errors().contains("Invalid"), result.errors());
        assertTrue(result.diagnostics().stream().anyMatch(d -> d.getKind() == javax.tools.Diagnostic.Kind.ERROR
                && d.getSource().getName().endsWith("Controller.java") && d.getLineNumber() == 4));
        assertFalse(Files.exists(result.file("META-INF/topolith/modules/sample.properties")));
    }

    @Test
    void ac_aud_01_invalid_package_and_class_declarations_report_their_elements() throws IOException {
        Map<String, String> sources = spring();
        sources.put("sample/package-info.java", """
                @io.github.rey5137.topolith.annotation.TopolithModule(id = "sample")
                @io.github.rey5137.topolith.contract.Audience("BadPackage") package sample;
                """);
        sources.put("sample/Controller.java", """
                package sample;
                @io.github.rey5137.topolith.contract.Audience("BadClass") class Controller { }
                """);
        Javac.Result result = compile(sources);
        assertFalse(result.success());
        assertTrue(result.errors().contains("BadPackage"), result.errors());
        assertTrue(result.errors().contains("BadClass"), result.errors());
        assertTrue(result.diagnostics().stream().anyMatch(d -> d.getSource().getName().endsWith("package-info.java")
                && d.getMessage(null).contains("TL0050") && d.getMessage(null).contains("BadPackage")));
        assertTrue(result.diagnostics().stream().anyMatch(d -> d.getSource().getName().endsWith("Controller.java")
                && d.getMessage(null).contains("TL0050") && d.getMessage(null).contains("BadClass")));
    }
}
