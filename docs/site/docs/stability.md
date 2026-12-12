# API stability

Topolith is pre-1.0; 0.3.1 is released on Maven Central. Every public type in every published module is marked `@Incubating`, and its shape may change
before `1.0.0`.

- Expect source and binary changes between minor releases. The changelog lists them under notes for adopters.
- The `TLnnnn` diagnostic codes are stable: a code's meaning is never reused.
- Read the changelog when you upgrade.
- Pin the version through `topolith-bom` so all Topolith artifacts move together.

## Published artifacts

All artifacts are under the group `io.github.rey5137`. Import `topolith-bom` and add only what you need:

| Artifact | When you need it |
|---|---|
| `topolith-parent` | Never directly; it is the build parent of the others. |
| `topolith-bom` | Always: pins every Topolith version. |
| `topolith-core` | In every `*-api` and `*-module` (`provided`), for `@TopolithModule`. |
| `topolith-spring-boot` | In every host. |
| `topolith-processor` | In the compiler's `annotationProcessorPaths` of every `*-api` and `*-module`. |
| `topolith-spring-test` | In tests: module modes per test, mock server, ArchUnit rules. |
| `topolith-spring-cloud` | For service-id discovery, live refresh, retry, circuit breaker or the Cloud Stream event transport. |
| `topolith-events` | For cross-module events with Spring Modulith and Kafka or AMQP. |
| `topolith-spring-cloud-gateway` | For [gateway audiences](audiences.md) on a servlet gateway host. |
| `topolith-tooling` | Rarely directly: the bytecode analysis and extraction report API that the Maven goals use. |
| `topolith-maven-plugin` | For the `verify`, `report`, `generate`, `adopt`, `prepare-recording` and `finalize-recording` goals. |

The samples are not published.

## Upgrading

Read the [changelog](https://github.com/rey5137/topolith/blob/main/CHANGELOG.md) before moving to a new version; it
lists breaking changes and notes for adopters. Change `<topolith.version>` in one place, rebuild every `*-api` and
`*-module` so their descriptors are regenerated, and keep the host and the modules it calls on matching versions (a
major `api-version` mismatch logs `TL0023`).

## Build tools

Maven is the tested build. There is no Gradle guide, none of the `topolith-maven-plugin` goals (`verify`, `report`,
`generate`, `adopt` and the recording goals) has a Gradle equivalent, and a real Gradle build is not part of the test
suite yet, so Gradle setups are unverified.
