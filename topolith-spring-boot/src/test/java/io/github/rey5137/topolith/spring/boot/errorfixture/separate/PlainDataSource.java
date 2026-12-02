package io.github.rey5137.topolith.spring.boot.errorfixture.separate;

import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** A persistence bean class inside the module's package, for the TL0007 checks of a non-internal module. */
public class PlainDataSource extends DriverManagerDataSource {
}
