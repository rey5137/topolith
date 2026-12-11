# Samples

The `samples/` directory is a reference adopter. It builds like an outside project would, and the code shown in the
guides is taken from it and checked against it by the build.

The hosts below and `payment-service` share `samples/topology.yml`. See [Topology as configuration](topology.md)
for their module placements and the Maven goal that packages them.

```mermaid
flowchart TB
    subgraph modules["Modules"]
        U["user: user-api, user-module, user-service"]
        P["payment: payment-api, payment-module, payment-service"]
    end
    subgraph hosts["Hosts"]
        M["monolith<br/>user, payment and inventory internal"]
        Hy["hybrid<br/>user internal, payment external"]
        N["payment-host<br/>payment internal, user none"]
        G["gateway<br/>user loopback, payment internal"]
    end
    U --> M
    P --> M
    U --> Hy
    P -. "payment-api only" .-> Hy
    Hy -- "HTTP" --> PS["payment-service"]
    U --> N
    P --> N
    U --> G
    P --> G
    T["payment-tests<br/>shared test cases"] --> M
    T --> Hy
    T --> N
```

## Modules

- `samples/user`: `user-api`, `user-module` and `user-service`. The module places orders and calls payment through
  the payment contract.
- `samples/payment`: `payment-api` (the `PaymentApi` contract, its values and its declared exceptions),
  `payment-module` and `payment-service`, which runs the module alone with `topolith.standalone=payment`.

## Hosts

| Host | Modes | Purpose |
|---|---|---|
| `samples/hosts/gateway` | `user` loopback, `payment` internal | Two audience gateways with token pass-through. |
| `samples/hosts/monolith` | `user`, `payment` and `inventory` internal | One process with all three modules. |
| `samples/hosts/hybrid` | `user` internal, `payment` external | `user` calls a separate `payment-service` over HTTP, by fixed URL or Consul. |
| `samples/hosts/payment-host` | `payment` internal, `user` none | A deployable payment host; `user` leaves no beans, routes, tables or auto-configurations. |

The hosts do not inherit Topolith's parent POM. They import only the platform BOM and enforce
`dependencyConvergence` and `requireUpperBoundDeps`, as an outside adopter would.

## Gateway host

`samples/hosts/gateway` serves the user module's `mobile` and `partner` audiences through gateways at
`/api/mobile/user/token` and `/api/partner/user/token`. User runs in loopback mode and payment runs internally.
The source paths `/source/mobile/user/token` and `/source/partner/user/token` answer 404 to direct client requests.
Each gateway has its own `X-Audience` response filter. See [gateway audiences](audiences.md) for the configuration.

The sample echoes the incoming `Authorization` header unchanged to demonstrate token pass-through. After building,
start Kafka as shown in [Getting started](guide/getting-started.md#5-running-monolith-vs-hybrid), then run the packaged host
and send a demonstration token:

```bash
java -jar samples/hosts/gateway/target/sample-gateway-<version>.jar   # the jar built in that target/ directory
curl -H 'Authorization: Bearer sample-client-token' http://localhost:8080/api/mobile/user/token
curl -H 'Authorization: Bearer sample-client-token' http://localhost:8080/api/partner/user/token
curl http://localhost:8080/actuator/topolith
```

Both token requests return `Bearer sample-client-token`; the actuator lists both audiences and the loopback target.
The normal verification run needs no Docker for this host. Its tests repeat the token and table assertions with user
internal or payment external, selecting a test-only stub for event transport. They also check that user `none`
leaves no audience handler or gateway route:

```bash
./mvnw -q verify -pl samples/hosts/gateway -am -Dsurefire.timeout=300
```

## Shared tests

`samples/payment-tests` holds the payment test cases that run unchanged against the monolith, hybrid and `none` hosts.
The hybrid end-to-end tests start `payment-service` in a Testcontainers container and reach it by fixed URL and through
Consul discovery, with a Kafka Testcontainer shared with payment-service. They need Docker and the packaged
`payment-service` JAR. The shared suite also polls user orders until the `PaymentCharged` receipt marks them paid;
the monolith and its native job exercise the same event in process. See [events](events.md).

`PaymentApi.find` is `@Idempotent`. The monolith's resilience tests use it: with retry on and a seeded loopback fault
it recovers, while `charge` makes one attempt; with the circuit breaker on, `PaymentDeclinedException` and
`PaymentNotFoundException` keep their types over loopback and external HTTP and the circuit stays closed.

## Legacy adoption pilot

- [`samples/legacy/inventory-service`](https://github.com/rey5137/topolith/tree/main/samples/legacy/inventory-service)
  is the original Boot service. CI checks its adoption reports against committed expectations.
- [`samples/legacy/inventory`](https://github.com/rey5137/topolith/tree/main/samples/legacy/inventory) splits the
  service into API, module and runner. The same contract tests run in its standalone runner and the monolith.
  The sample's history SQL upgrades a database created by the original service without running migrations twice.
  CI regenerates it by running `topolith:adopt` in apply mode on a temporary copy of the original service and
  compares it with the committed script.

See the [legacy adoption checklist](guide/legacy-adoption.md) for the workflow the pilot exercises.

## Running

Install the reactor once, then run a host:

```bash
./mvnw -q install -DskipTests
./mvnw -pl samples/hosts/monolith spring-boot:run
```

For the hybrid topology, start Kafka on port 9092, then `payment-service` (port 8081) and the hybrid host (port 8080):

```bash
./mvnw -pl samples/payment/payment-service spring-boot:run
./mvnw -pl samples/hosts/hybrid spring-boot:run
```

`user-service`, hybrid and gateway use Kafka for events crossing module boundaries. Each reads
`KAFKA_BOOTSTRAP_SERVERS` (default `localhost:9092`); the standalone user service receives payment events while
calling payment over HTTP. Gateway also uses Kafka when user runs in loopback mode. Its internal payment publisher
uses a JDBC publication registry, with the sample database held in memory.

See [Getting started](guide/getting-started.md) for the short tour, and the [Worked example](guide/worked-example.md)
for every piece of the samples explained step by step, with recorded requests and responses.
