package io.github.rey5137.topolith.core;

import java.util.List;

/** Shared name-based contract and event restrictions (D-56, R-ARCH-02). */
@Incubating
public final class ProhibitedTypes {
    public static final List<String> SUPERTYPES = List.of("org.springframework.data.domain.Slice",
            "java.util.stream.BaseStream", "java.io.InputStream", "org.hibernate.proxy.HibernateProxy",
            "org.hibernate.collection.spi.PersistentCollection", "java.lang.reflect.Proxy");
    public static final String ENTITY_ANNOTATION = "jakarta.persistence.Entity";

    private ProhibitedTypes() { }
}
