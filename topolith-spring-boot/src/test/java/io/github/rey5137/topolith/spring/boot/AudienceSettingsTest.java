package io.github.rey5137.topolith.spring.boot;

import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

import io.github.rey5137.topolith.core.Descriptors;
import io.github.rey5137.topolith.core.ModuleDescriptor;
import io.github.rey5137.topolith.core.TopolithCode;
import io.github.rey5137.topolith.spring.boot.fixture.host.Hosts.Host;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class AudienceSettingsTest {
    @TempDir
    Path root;

    @BeforeEach
    void descriptor() throws Exception {
        Path file = root.resolve("META-INF/topolith/modules/sample.properties");
        Files.createDirectories(file.getParent());
        try (Writer out = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            Descriptors.write(ModuleDescriptor.builder("sample").packageName("example.sample")
                    .apiVersion("1.0.0").audiences(Set.of("mobile", "partner", "sample-app")).build(), out);
        }
    }

    @Test
    void ac_aud_09_invalid_and_undeclared_names_fail() throws Exception {
        fails(TopolithCode.TL0052, "topolith.audiences.[bad_name].path=/bad");
        fails(TopolithCode.TL0052, "topolith.audiences.unknown.path=/unknown");
        fails(TopolithCode.TL0052, "topolith.audiences.[" + "a".repeat(64) + "].path=/long");
    }

    @Test
    void ac_aud_09_missing_blank_and_relative_paths_fail() throws Exception {
        fails(TopolithCode.TL0053, "topolith.audiences.mobile.other=value");
        fails(TopolithCode.TL0053, "topolith.audiences.mobile.path= ");
        fails(TopolithCode.TL0053, "topolith.audiences.mobile.path=mobile");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"/mobile/**", "/s*", "/mob?le", "/{mobile}", "/a}"})
    void ac_aud_09_pattern_paths_fail(String path) throws Exception {
        fails(TopolithCode.TL0053, "topolith.audiences.mobile.path=" + path);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"/a/../b", "/a//b", "/a;x", "/a%2Fb", "/a b", "/a#b",
            "/./a", "/caf\u00e9"})
    void ac_aud_09_non_literal_segments_fail(String path) throws Exception {
        fails(TopolithCode.TL0053, "topolith.audiences.mobile.path=" + path);
    }

    @Test
    void ac_aud_09_pchar_segments_and_trailing_slashes_are_valid() throws Exception {
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root)) {
            runner(loader).withPropertyValues("topolith.audiences.mobile.path=/a-b/c_d.e~",
                    "topolith.audiences.partner.path=/p/q//").run(context -> {
                        assertNull(context.getStartupFailure());
                        assertEquals("/a-b/c_d.e~", context.getBean(TopologyResolver.Resolution.class)
                                .audiences().get("mobile"));
                    });
        }
    }

    @Test
    void ac_aud_09_equal_nested_and_contract_prefixes_fail() throws Exception {
        fails(TopolithCode.TL0053, "topolith.audiences.mobile.path=/api",
                "topolith.audiences.partner.path=/api/");
        fails(TopolithCode.TL0053, "topolith.audiences.mobile.path=/api",
                "topolith.audiences.partner.path=/api/partner");
        fails(TopolithCode.TL0053, "topolith.audiences.mobile.path=/sample/api");
        fails(TopolithCode.TL0053, "topolith.audiences.mobile.path=/");
    }

    @Test
    void ac_aud_09_reserved_path_fails_even_for_unknown_module() throws Exception {
        fails(TopolithCode.TL0054, "topolith.audiences.mobile.path=/mobile",
                "topolith.audiences.mobile.modules.absent.path=/override");
    }

    @Test
    void ac_aud_09_distinct_paths_bind_for_declared_audiences_of_none_module() throws Exception {
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root)) {
            runner(loader).withPropertyValues("topolith.audiences.mobile.path=/api",
                    "topolith.audiences.partner.path=/api2").run(context -> {
                        assertNull(context.getStartupFailure());
                        assertEquals(Map.of("mobile", "/api", "partner", "/api2"),
                                context.getBean(TopologyResolver.Resolution.class).audiences());
                    });
        }
    }

    private void fails(TopolithCode code, String... properties) throws Exception {
        try (Fixtures.RecordingLoader loader = new Fixtures.RecordingLoader(root)) {
            runner(loader).withPropertyValues(properties).run(context ->
                    LoopbackTest.fails(context.getStartupFailure(), code, "audience"));
        }
    }

    private ApplicationContextRunner runner(ClassLoader loader) {
        return new ApplicationContextRunner().withClassLoader(loader).withUserConfiguration(Host.class)
                .withPropertyValues("spring.liquibase.enabled=false", "topolith.modules.sample.mode=none");
    }
}
