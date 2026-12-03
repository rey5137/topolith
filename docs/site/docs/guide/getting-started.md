# Getting Started

Topolith lets a Spring Boot business module run in-process (`internal`), remote (`external`) or not at all (`none`),
chosen per host in configuration, without changing the module's code. Version 0.1.0 is on Maven Central under the group
`io.github.rey5137`.

## Prerequisites

- Java 21 and Spring Boot 4 (the BOM manages the Boot and Spring Cloud versions Topolith is built against).
- Maven 3.9 or later. Maven is the tested build; there is no Gradle guide or Gradle-tested setup yet.
- Docker, only for the Kafka-backed hybrid example in [Running Monolith vs Hybrid](#5-running-monolith-vs-hybrid).

## Terms used on this page

| Term | Meaning |
|---|---|
| Module | A business package tagged with `@TopolithModule`, split into an `<id>-api` contract JAR and an `<id>-module` implementation JAR. |
| Host | A Spring Boot application that depends on `topolith-spring-boot` and states a mode for every module on its classpath. |
| `*-service` | A host that runs one module (for example `payment-service`) so that other hosts can call it. |
| Contract | The `*-api` interface (with `@HttpExchange` methods) that callers use, in-process or over HTTP. |
| Descriptor | The `META-INF/topolith/**` properties files the annotation processor writes at compile time. |
| `internal` | The module runs in this JVM. |
| `external` | The module runs elsewhere; calls go over HTTP to `remote.url` or `remote.service-id`. |
| `loopback` | The module runs in this JVM, but calls go through its own HTTP routes, to test parity or serve a gateway. |
| `none` | The module contributes nothing to this host, even when its JAR is on the classpath. |

See [Modes](../modes.md) and [How it fits together](../architecture.md) for the full definitions.

## 1. Import the Platform BOM

An adopter project sets `<topolith.version>` to the Topolith release and imports `topolith-bom` in
`<dependencyManagement>`. The BOM manages Topolith modules together with their baseline Spring Boot and Spring Cloud
versions:

```text
<properties>
    <topolith.version>0.1.0</topolith.version>
</properties>
```

<!-- snippet: samples/hosts/pom.xml#bom-import -->
```xml
<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>io.github.rey5137</groupId>
            <artifactId>topolith-bom</artifactId>
            <version>${topolith.version}</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>
```

### Dependencies by role

With the BOM imported, Topolith dependencies need no `<version>`:

| Artifact in your build | Add |
|---|---|
| Host (`<id>-service` or composed host) | `io.github.rey5137:topolith-spring-boot`, plus the `<id>-api` and `<id>-module` JARs it runs. A host that sets any module `external` also needs `org.springframework.boot:spring-boot-starter-restclient`. |
| `<id>-api` | `io.github.rey5137:topolith-core` (`provided`; it carries `@TopolithModule`), `org.springframework:spring-web` (for `@HttpExchange`) and the processor in `annotationProcessorPaths` (step 3). |
| `<id>-module` | The `<id>-api` JAR, `topolith-core` (`provided`), the Spring starters the module itself uses, and the processor in `annotationProcessorPaths` (step 3). |
| Tests | `io.github.rey5137:topolith-spring-test` in `test` scope (step 6). |

```text
<dependency>
    <groupId>io.github.rey5137</groupId>
    <artifactId>topolith-spring-boot</artifactId>
</dependency>
<dependency><!-- only when a module is external -->
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-restclient</artifactId>
</dependency>
```

Other artifacts are optional: `topolith-spring-cloud` (service-id discovery, live refresh, retry and circuit breaker),
`topolith-events` (cross-module events), `topolith-spring-cloud-gateway` ([gateway audiences](../audiences.md)) and
`topolith-maven-plugin` (the `verify` goal). See [API stability](../stability.md#published-artifacts).

## Minimal start

To see Topolith in an existing Spring Boot application with no remote calls:

1. Import the BOM and add `topolith-spring-boot` to the application.
2. Put `@TopolithModule(id = "orders")` on a `package-info.java` in the package you want as a module, and add the
   processor to the compiler plugin (step 3 shows the block).
3. State the mode in `application.yml`:

    ```text
    topolith:
      modules:
        orders:
          mode: internal
    ```

4. Start the application. A valid topology starts as usual and adds nothing to the console. An invalid one stops with a
   `TLnnnn` code and a fix-it message (for example `TL0001` if the `mode` line is missing; see
   [Troubleshooting](troubleshooting.md)). With Spring Boot Actuator added and the `topolith` endpoint exposed, `GET /actuator/topolith`
   reports the topology.

Splitting the module into `-api` and `-module` JARs is what lets other hosts run it as `external`; steps 2 to 4 show
that layout.

## 2. Declare a Module (`*-api` and `*-module`)

Split a module into a contract JAR (`<id>-api`) and an implementation JAR (`<id>-module`). The contract interface
carries Spring's `@HttpExchange` methods so it works both in-process and over HTTP:

<!-- snippet: samples/payment/payment-api/src/main/java/io/github/rey5137/topolith/samples/payment/api/PaymentApi.java#payment-api -->
```java
/** The payment contract every topology consumes. */
@HttpExchange
public interface PaymentApi {
    /** Charges a payment and returns the stored result. */
    @PostExchange("/charges")
    ChargeResult charge(@RequestBody ChargeRequest request);

    /** Finds a charge by id; a read, so a client with retry enabled may repeat it (R-EXT-14). */
    @Idempotent
    @GetExchange("/charges/{id}")
    ChargeResult find(@PathVariable("id") String id);

    /** Reports the {@code requestId} MDC value and the tenant the provider sees for this call. */
    @GetExchange("/context")
    CallContext context();

    /** Reports the principal name and authorities the provider sees for this call. */
    @GetExchange("/caller")
    CallerIdentity caller();
}
```

In `<id>-module`, place `@TopolithModule` on `package-info.java` in the module's root package:

<!-- snippet: samples/payment/payment-module/src/main/java/io/github/rey5137/topolith/samples/payment/package-info.java#payment-module-descriptor -->
```java
@TopolithModule(id = "payment", api = "io.github.rey5137.topolith.samples.payment.api")
package io.github.rey5137.topolith.samples.payment;

import io.github.rey5137.topolith.annotation.TopolithModule;
```

When a module depends on another module's contract, list the dependency in `requires`:

<!-- snippet: samples/user/user-module/src/main/java/io/github/rey5137/topolith/samples/user/package-info.java#user-module-descriptor -->
```java
@TopolithModule(id = "user", api = "io.github.rey5137.topolith.samples.user.api", requires = "payment")
package io.github.rey5137.topolith.samples.user;

import io.github.rey5137.topolith.annotation.TopolithModule;
```

## 3. Configure the Annotation Processor

Configure `topolith-processor` and `topolith-core` (at `${topolith.version}`) on `maven-compiler-plugin`'s
`<annotationProcessorPaths>`. Use the same block in both `<id>-api` (which gets
`META-INF/topolith/apis/<id>.properties`) and `<id>-module` (which gets `META-INF/topolith/modules/<id>.properties`);
the example shows the `payment-module` copy. A host needs no processor.

`-Atopolith.apiVersion` is the version recorded in the descriptors as `api-version`. Hosts compare it with the remote
provider's at readiness (`TL0023`, a warning, on a major mismatch), so pass the artifact's own version. If the option is
missing or blank, compilation fails with `TL0013` (see [diagnostic codes](../diagnostics.md)).

<!-- snippet: samples/payment/payment-module/pom.xml#processor-config -->
```xml
<plugin>
    <groupId>org.apache.maven.plugins</groupId>
    <artifactId>maven-compiler-plugin</artifactId>
    <configuration>
        <annotationProcessorPaths>
            <path>
                <groupId>io.github.rey5137</groupId>
                <artifactId>topolith-processor</artifactId>
                <version>${topolith.version}</version>
            </path>
            <path>
                <groupId>io.github.rey5137</groupId>
                <artifactId>topolith-core</artifactId>
                <version>${topolith.version}</version>
            </path>
        </annotationProcessorPaths>
        <compilerArgs>
            <arg>-Atopolith.apiVersion=${project.version}</arg>
        </compilerArgs>
    </configuration>
</plugin>
```

## 4. Choose Modes in a Host (`monolith` vs `hybrid` vs `none`)

A host is a standard Spring Boot application that depends on `topolith-spring-boot` and states the mode of every known
module on its classpath. Any host that configures an `external` module must also include
`org.springframework.boot:spring-boot-starter-restclient` (otherwise startup fails with `TL0026`); service-id
discovery via `remote.service-id` additionally requires `org.springframework.cloud:spring-cloud-starter-loadbalancer`
(`TL0009`).

In a **monolith** host, both `user` and `payment` run `internal`:

<!-- snippet: samples/hosts/monolith/src/main/resources/application.yml#monolith-modes -->
```yaml
topolith:
  modules:
    user:
      mode: internal
      expose:
        enabled: true
    payment:
      mode: internal
```

In a **hybrid** host, `user` runs `internal` while `payment` is `external` over HTTP (`remote.url` or
`remote.service-id`):

<!-- snippet: samples/hosts/hybrid/src/main/resources/application.yml#hybrid-modes -->
```yaml
topolith:
  modules:
    user:
      mode: internal
      expose:
        enabled: true
    payment:
      mode: external
      remote:
        # payment-service's port (8081); HybridPaymentTest overrides it with the container's mapped port
        url: http://localhost:8081
        connect-timeout: 2s
        read-timeout: 5s
```

In a **payment-only** host, `payment` is `internal` and `user` is `none` (contributing no beans, routes, entities or
migrations even when `user-module` is on the classpath):

<!-- snippet: samples/hosts/payment-host/src/main/resources/application.yml#payment-host-modes -->
```yaml
topolith:
  modules:
    payment:
      mode: internal
    user:
      mode: none
```

## 5. Running Monolith vs Hybrid

To try Topolith without wiring your own project first, run the repository's samples.

The samples need a checkout, because the sample modules are not published; the earlier
steps are what you do in your own project.

```bash
git clone https://github.com/rey5137/topolith
cd topolith
```

The commands below are repo-only (`./mvnw -pl samples/...` runs from the clone). Install the reactor modules once, then
run the monolith host (port 8080, both modules in-process):

```bash
./mvnw -q install -DskipTests
./mvnw -pl samples/hosts/monolith spring-boot:run
```

In another terminal, place an order:

```console
$ curl -s -H 'Content-Type: application/json' \
    -d '{"reference":"order-42","amount":25.00}' localhost:8080/user/orders
{"id":"7e828dbf-4aed-432e-a634-1a06da23b2c8","paymentId":"7a62e59f-0b06-4827-853f-4d249f4f9699","reference":"order-42","amount":25.00}
```

The ids differ on every run.

For the hybrid topology, start Kafka (requires Docker and port 9092 free), then `payment-service` on port 8081 and
finally the hybrid host on port 8080. Payment charges cross HTTP at `http://localhost:8081`; their events return to
user through Kafka. Run each Maven command in a separate terminal:

```bash
docker run --rm -d -p 9092:9092 apache/kafka:3.9.1
```

```bash
./mvnw -pl samples/payment/payment-service spring-boot:run
./mvnw -pl samples/hosts/hybrid spring-boot:run
```

The same `curl` returns the same response apart from the ids: only the topology changed. Stop the Kafka container
afterwards with `docker stop <container-id>` using the id printed by `docker run`.

## 6. Testing with `topolith-spring-test`

Add `topolith-spring-test` in `<scope>test</scope>` to override module modes per test class with `@TopolithModuleMode`
and stub external modules with `@TopolithMock` and `TopolithMockServer`:

<!-- snippet: samples/hosts/monolith/src/test/java/io/github/rey5137/topolith/samples/hosts/monolith/MonolithMockPaymentTest.java#test-helpers-mock -->
```java
@Import(StubPaymentEvents.class)
@SpringBootTest(classes = MonolithApplication.class,
        properties = "spring.datasource.url=jdbc:h2:mem:monolith-mock;DB_CLOSE_DELAY=-1")
@TopolithModuleMode(id = "user", mode = Mode.INTERNAL)
@TopolithModuleMode(id = "payment", mode = Mode.EXTERNAL)
class MonolithMockPaymentTest {
    @TopolithMock(id = "payment")
    TopolithMockServer paymentMock;

    @Autowired
    UserApi userApi;

    @Test
    void user_places_order_against_mocked_external_payment() {
        paymentMock.stub("POST", "/charges", 200,
                "{\"id\":\"chg-1\",\"reference\":\"ord-1\",\"amount\":10.00,\"status\":\"CHARGED\",\"tags\":[]}");

        OrderView order = userApi.placeOrder(new PlaceOrderRequest("ord-1", new BigDecimal("10.00")));

        assertEquals("chg-1", order.paymentId());
        assertEquals(1, paymentMock.requests().size());
        TopolithMockServer.Request recorded = paymentMock.requests().get(0);
        assertEquals("POST", recorded.method());
        assertEquals("/payment/charges", recorded.path());
        assertEquals("{\"reference\":\"ord-1\",\"amount\":10.00,\"tags\":[]}", recorded.body());
    }
}
```

## Next

The [Worked example](worked-example.md) walks through every piece of the samples step by step: contract values,
declared exceptions, the calling module, each host's configuration, recorded requests and responses, and the shared
tests.
