# Legacy Service Adoption Checklist

After compiling the legacy service, run the `topolith:adopt` goal using its full Maven coordinates.
Replace `<version>` with your Topolith version and `<id>` with the module id in
`mvn io.github.rey5137:topolith-maven-plugin:<version>:adopt -Dtopolith.module=<id>`.
The goal reads compiled classes, resources and the effective POM. It needs neither a running service nor a database
connection. If the goal cannot infer a single contract package, pass `-Dtopolith.adopt.api=<package>`. TL0097 reports
an absent or ambiguous module or contract package.

Read `<id>.json` or `<id>.md` under `${project.build.directory}/topolith/adopt/` in the project that owns the
report. This defaults to `target/topolith/adopt/`. In a reactor, the last selected non-POM project owns the
report. Both reports list the seven steps. `DONE` means the check found no work, `TODO` gives findings and
suggested fixes, and `NOT_APPLICABLE` means the step had nothing to inspect.

Add `-Dtopolith.adopt.apply=true` to the report command to write the missing descriptor and move eligible migrations.
Apply refuses an existing target with TL0098 and leaves the source tree unchanged.

For databases built by the legacy service, save the generated `<id>-history.sql` outside the build directory
while the legacy migration settings are still visible to the goal. Save it before moving those settings to the
runner's configuration in step 3 and before running `clean`. A later report can assume default history tables
once the goal stops seeing the legacy settings. Run the saved script once per existing database before the first
deployment with moved migrations. It copies migration history into the module's tracking tables so the moved
migrations do not run again.

The goal writes the script alongside the reports when it can generate history for migrations placed under
`db/modules/<id>`. It infers the dialect from the JDBC driver in the effective POM.
Use `-Dtopolith.adopt.dialect=<name>` to override it or supply a missing dialect. Supported values are `h2`,
`postgresql`, `mysql`, `mariadb`, `sqlserver` and `oracle`.

Review the changes and complete the manual steps below. Refresh the report with
`mvn clean compile io.github.rey5137:topolith-maven-plugin:<version>:adopt`, passing the same module and contract
options and repeating any `-Dtopolith.adopt.dialect` override. Apply ignores Maven resource include and exclude filters, so check
moved files against your resource configuration.

Use `-Dtopolith.adopt.fail-on=todo` in CI once the service is adopted. It fails with TL0099 if any step is still
`TODO`, after writing both reports. The default is `none`.

Other hosts can consume the service in `external` mode before it is ready to bundle. They need its `<id>-api`
artifact or their own client. After adoption, use the [data-ownership checks](../data-ownership.md) to test table
boundaries. Compare the pilot's
[legacy service](https://github.com/rey5137/topolith/tree/main/samples/legacy/inventory-service) with the
[adopted module](https://github.com/rey5137/topolith/tree/main/samples/legacy/inventory), which runs both standalone
and in the monolith.

## 1. Split into a library JAR and a thin `main`

- **Report.** Looks for a plain `<id>-module` JAR and a separate `<id>-service` runner when the reactor uses
  Boot repackage. The finding names the target layout.
- **Apply.** Leaves the reactor and source layout as they are.
- **Manual.** Move contracts into `<id>-api` and the implementation into `<id>-module`. Keep both as plain JARs.
  Move Boot's `repackage` execution to the thin `<id>-service` runner so it repackages only that JAR. Keep the
  main class there and set `topolith.standalone=<id>` in its configuration.

<!-- snippet: samples/payment/payment-service/src/main/java/io/github/rey5137/topolith/samples/payment/service/PaymentServiceApplication.java#payment-service-main -->
```java
/** Standalone payment service: only payment defaults to internal. */
@EnableAsync(proxyTargetClass = true)
@SpringBootApplication
public class PaymentServiceApplication {
    public static void main(String[] args) {
        new SpringApplicationBuilder(PaymentServiceApplication.class)
                .properties("spring.config.location=classpath:/config/payment-service/")
                .run(args);
    }
}
```

## 2. Add `@TopolithModule` in `package-info.java`

- **Report.** Checks for `@TopolithModule` on the root package and the processor option `-Atopolith.apiVersion`.
- **Apply.** Writes the missing descriptor in `package-info.java` when it can identify a single source root.
- **Manual.** Configure `topolith-processor` in the Maven compiler's `annotationProcessorPaths` and pass
  `-Atopolith.apiVersion=${project.version}` in both the `<id>-api` and `<id>-module` POMs. Use the same
  `@TopolithModule` annotation in both artifacts and check for the generated API descriptor in the API JAR
  and the module descriptor in the module JAR under `META-INF/topolith/`.

In `payment-module`, put the declaration in the module root's `package-info.java`.

<!-- snippet: samples/payment/payment-module/src/main/java/io/github/rey5137/topolith/samples/payment/package-info.java#payment-module-descriptor -->
```java
@TopolithModule(id = "payment", api = "io.github.rey5137.topolith.samples.payment.api")
package io.github.rey5137.topolith.samples.payment;

import io.github.rey5137.topolith.annotation.TopolithModule;
```

In `payment-api`, put `@TopolithModule(id = "payment", api = "io.github.rey5137.topolith.samples.payment.api")`
directly above `package io.github.rey5137.topolith.samples.payment.api;` in the API package's `package-info.java`.
Follow the package declaration with `import io.github.rey5137.topolith.annotation.TopolithModule;`.

## 3. Move `application.yml` defaults to `config/modules/<id>.yml`

- **Report.** Lists application configuration keys and where they belong. It assigns `<id>.*` keys to the
  module and the remaining keys to the runner. It also looks for configuration names declared in the build
  or application files via `spring.config.name`.
- **Apply.** Leaves configuration files as they are.
- **Manual.** Move defaults into `config/modules/<id>.yml` or `.properties` in the module descriptor's classpath
  root. Use `config/modules/<id>-<profile>.yml` or `.properties` for profile variants. Bind settings with
  `@ConfigurationProperties(prefix="<id>")` and keep runner settings under `config/<id>-service/`. Host and
  runner settings override module defaults, which load in `internal` and `loopback` modes.

<!-- snippet: samples/payment/payment-module/src/main/java/io/github/rey5137/topolith/samples/payment/PaymentProperties.java#payment-properties -->
```java
/** Binds payment settings, including defaults from {@code config/modules/payment.yml}. */
@ConfigurationProperties(prefix = "payment")
public class PaymentProperties {
    private BigDecimal maxAmount;

    public BigDecimal getMaxAmount() {
        return maxAmount;
    }

    public void setMaxAmount(BigDecimal maxAmount) {
        this.maxAmount = maxAmount;
    }
}
```

## 4. Module-owned `DataSource`/EMF/TX manager (pattern A), or shared JPA with entities filtered

- **Report.** Flags persistence beans that are default candidates and entities or repositories outside the
  module's packages. For a bean with a conventional Boot name such as `dataSource`, the finding advises a
  module-specific name and qualifier.
- **Apply.** Leaves persistence wiring as it is.
- **Manual.** Choose shared JPA or Spring Data JDBC with module-scoped entities and repositories, or own the
  persistence beans in the module. For module-owned beans, use `@Bean(defaultCandidate = false)` and inject
  by qualifier. Rename any module-owned bean whose name the composed host also registers through Boot
  auto-configuration, even if the bean already has `defaultCandidate = false` and the report skips it. For
  example, rename `dataSource` to `inventoryDataSource` and inject it with `@Qualifier("inventoryDataSource")`.

## 5. Flyway or Liquibase location `db/modules/<id>`

- **Report.** Finds Flyway scripts and Liquibase changelogs at default or configured locations, lists the
  history tables and flags missing dialects, unresolved locations and ambiguous history schemas.
- **Apply.** Moves eligible migrations to `db/modules/<id>`. If any Liquibase reference needs editing, apply skips
  all planned migration moves, including Flyway scripts, and lists the references in the report.
- **Manual.** Resolve skipped moves and configure the module's runner and tracking tables. Keep the module
  directory outside `db/migration` so a host's recursive Flyway scan cannot pick it up. Run the saved history SQL
  before deploying to existing databases and confirm the moved migrations are recognised as applied.

## 6. Fixed path prefix `/<id>`

- **Report.** Lists handler mappings before and after adding `/<id>`, including duplicate prefixes and mappings
  on controllers that lack a contract.
- **Apply.** Leaves controllers and contracts as they are.
- **Manual.** Implement the module's `@HttpExchange` contract on its controller and keep paths relative to the
  module root. Test routes under `/<id>/...` in a host with `topolith.modules.<id>.expose.enabled=true`.

<!-- snippet: samples/payment/payment-module/src/main/java/io/github/rey5137/topolith/samples/payment/PaymentController.java#payment-controller-header -->
```java
/** Serves the payment contract under the module's fixed {@code /payment} prefix. */
@RestController
public class PaymentController implements PaymentApi {
```

## 7. Upgrade to the platform BOM's Boot major version

- **Report.** Compares the Boot major version and managed dependency versions with `topolith-bom`.
- **Apply.** Leaves the POM as it is.
- **Manual.** Import the BOM, align the Boot major and resolve the dependencies it flags. Run the host's Maven
  Enforcer rules to check dependency convergence and upper bounds.

<!-- snippet: samples/hosts/pom.xml#host-enforcer -->
```xml
<plugin>
    <groupId>org.apache.maven.plugins</groupId>
    <artifactId>maven-enforcer-plugin</artifactId>
    <version>3.7.0</version>
    <executions>
        <execution>
            <id>host-enforce</id>
            <goals>
                <goal>enforce</goal>
            </goals>
            <configuration>
                <rules>
                    <dependencyConvergence/>
                    <requireUpperBoundDeps/>
                </rules>
            </configuration>
        </execution>
    </executions>
</plugin>
```
