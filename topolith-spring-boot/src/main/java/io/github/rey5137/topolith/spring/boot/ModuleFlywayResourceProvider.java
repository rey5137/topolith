package io.github.rey5137.topolith.spring.boot;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.Location;
import org.flywaydb.core.api.ResourceProvider;
import org.flywaydb.core.api.configuration.Configuration;
import org.flywaydb.core.api.resource.LoadableResource;
import org.flywaydb.core.internal.util.BomStrippingReader;
import org.flywaydb.core.internal.util.StringUtils;

import org.springframework.core.io.Resource;
import org.springframework.core.io.support.ResourcePatternResolver;

/** Uses Spring's native resource enumeration for the fixed module locations (AC-AOT-09). */
final class ModuleFlywayResourceProvider implements ResourceProvider {
    private final List<LoadableResource> resources = new ArrayList<>();

    ModuleFlywayResourceProvider(Configuration configuration, ResourcePatternResolver resolver) {
        for (Location location : configuration.getLocations()) {
            String root = location.getPath() + "/";
            try {
                for (Resource resource : resolver.getResources("classpath*:" + root + "**")) {
                    if (resource.isReadable()) {
                        resources.add(new Script(resource, root, configuration.getEncoding()));
                    }
                }
            } catch (IOException ex) {
                throw new FlywayException("Unable to scan module Flyway location " + location, ex);
            }
        }
    }

    @Override
    public LoadableResource getResource(String name) {
        return resources.stream().filter(resource -> resource.getRelativePath().equalsIgnoreCase(name)
                || resource.getAbsolutePath().equalsIgnoreCase(name)).findFirst().orElse(null);
    }

    @Override
    public Collection<LoadableResource> getResources(String prefix, String[] suffixes) {
        return resources.stream().filter(resource -> StringUtils.startsAndEndsWith(
                resource.getFilename(), prefix, suffixes)).sorted().toList();
    }

    private static final class Script extends LoadableResource {
        private final Resource resource;
        private final Charset encoding;
        private final String relativePath;
        private final String absolutePath;
        private final String pathOnDisk;

        Script(Resource resource, String root, Charset encoding) throws IOException {
            this.resource = resource;
            this.encoding = encoding;
            pathOnDisk = org.springframework.util.StringUtils.uriDecode(
                    resource.getURL().getPath(), StandardCharsets.UTF_8);
            relativePath = pathOnDisk.substring(pathOnDisk.lastIndexOf(root) + root.length());
            absolutePath = root + relativePath;
        }

        @Override
        public Reader read() {
            try {
                return new BomStrippingReader(new InputStreamReader(resource.getInputStream(), encoding.newDecoder()));
            } catch (IOException ex) {
                throw new FlywayException("Unable to read module Flyway resource " + absolutePath, ex);
            }
        }

        @Override
        public String getAbsolutePath() {
            return absolutePath;
        }

        @Override
        public String getAbsolutePathOnDisk() {
            return pathOnDisk;
        }

        @Override
        public String getFilename() {
            return resource.getFilename();
        }

        @Override
        public String getRelativePath() {
            return relativePath;
        }
    }
}
