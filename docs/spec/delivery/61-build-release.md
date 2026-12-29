# 61 — Build, dependencies and release

This file specifies the reactor, dependency boundaries, reference adopter and release artifacts.
It routes build, layering, documentation and publishing work.

## Rules

### R-BUILD-01 — Reactor and platform

The reactor contains core, Spring Boot integration, optional `topolith-spring-cloud`,
`topolith-spring-cloud-gateway` and `topolith-events`, processor, `topolith-spring-test`, `topolith-maven-plugin`, a BOM
and samples. It also builds `topolith-tooling`, a build-time module using only the JDK, `topolith-core`, ASM and
SnakeYAML (D-214). The unpublished `topolith-contract-tests` module checks the Spring modules, tooling and
Maven plugin on a test-only class path. It is excluded from the BOM and publication.
The BOM supplies the optional events module's version (RFC 0004, D-184).
Use Java 21, Spring Boot 4.2 and Spring Framework 7; Spring Cloud 2026.0 supplies discovery and refresh in the optional
Cloud module and SCG Server MVC in the optional gateway module. Implements INV-7, D-10, D-18, D-20 and D-140.

- AC-BUILD-01 (M0.2): A clean checkout builds core, Spring Boot, optional Cloud, processor, Spring test and samples;
  the BOM includes the Cloud integration.
- AC-BUILD-02 (M0.2): The platform selects the Java and Spring baseline and supplies Topolith BOM entries. The BOM
  also imports `spring-boot-dependencies`, `spring-cloud-dependencies` and `spring-modulith-bom`, so a host importing
  only it gets Boot, Cloud, Modulith and Topolith versions (D-68, D-301).
- AC-BUILD-18 (M9.5): The reactor builds the optional gateway module and the BOM supplies its version.
- AC-BUILD-20 (M10.5): The reactor builds `topolith-maven-plugin`, which provides `topolith:verify` bound to the Maven
  `verify` phase.
- AC-BUILD-26 (M11.4): The reactor builds optional `topolith-events` and the BOM supplies its version.
  Covered by `EventModuleBuildTest.ac_build_26_*`.
- AC-BUILD-29 (M12.2): The reactor builds `topolith-tooling` with only JDK, `topolith-core`, ASM and SnakeYAML
  dependencies.

### R-BUILD-02 — Dependency boundaries

`topolith-core` imports only the JDK; Spring imports live only in `topolith-spring-*` and optional `topolith-events`
modules. Spring Cloud, Spring Modulith, Kafka and AMQP integrations live only in optional modules, behind
`@ConditionalOnClass`. Modules depend on other business modules
only through `*-api`. Spring Cloud Gateway Server MVC dependencies and imports live only in the optional
`topolith-spring-cloud-gateway` module, whose base package is
`io.github.rey5137.topolith.spring.cloud.gateway`; the SCG import rule is scoped to that package and its
subpackages. The gateway and events modules may use the `spring.boot.internal` seam (D-109, D-147, D-196).
`topolith-tooling` is build-time only: no runtime module depends on it; only `topolith-maven-plugin` and tests may
depend on it. An ArchUnit rule checks this boundary (M12.2, D-214). Implements INV-5 and INV-7.

RFC 0004's event layering assigns each piece as follows:

- `@TopolithEvent`: `topolith-core`, with only JDK dependencies.
- `EventTransport`, startup checks and the `EventListenerFactory` decorator: `topolith-spring-boot`, without a
  Modulith or broker dependency.
- The Modulith adapter and Kafka and AMQP inbound: optional `topolith-events`, guarded by `@ConditionalOnClass` for
  Modulith and each broker's classes.
- The Cloud Stream adapter: optional `topolith-spring-cloud`, guarded by `@ConditionalOnClass(StreamBridge)`.
- The in-memory transport: `topolith-spring-test`, for tests only.
- AOT processing and hints: the module that owns the hinted types.
- `topolith:verify`: `topolith-maven-plugin`.

AC-EVT-01 and AC-EVT-18 cover the marker and SPI; AC-EVT-21 and AC-EVT-22 cover the test transport, and AC-AOT-16
covers event hints. The optional adapters retain INV-2's no-activation behavior for `none` modules (R-EVT-05/06).

The `topolith-maven-plugin` module's `topolith:verify` goal checks a hand-written descriptor's `package`, `provides`,
`requires`, `audiences` and `publishes` against the module's compiled classes. Each mismatch fails the build with
TL0066 identifying the mismatched field; a generated descriptor passes trivially. This lifts D-19 (D-173); a Gradle
equivalent is deferred. The `publishes` check arrives with event declarations in M11.2. It also fails with TL0068
when a `publishes` entry or compiled marked type is an interface, annotation, enum, abstract, non-final or inner
class (D-204).

- AC-BUILD-03 (M0.3): A deliberately bad fixture proves a non-JDK core dependency fails the ArchUnit layering rule.
- AC-BUILD-04 (M0.3): A deliberately bad fixture proves Spring outside `topolith-spring-*` or `topolith-events` fails
  the layering rule.
- AC-BUILD-05 (M0.3): Bad fixtures prove Cloud and Modulith dependencies outside optional modules fail layering.
- AC-BUILD-06 (M0.3): Optional Cloud and Modulith integrations are guarded by `@ConditionalOnClass`.
- AC-BUILD-07 (M3.1): A module depending on another module's implementation instead of its API fails boundary checks.
- AC-BUILD-19 (M9.5): The package-scoped layering rule permits SCG Server MVC imports in the gateway base package
  and its subpackages; a fixture importing it elsewhere, including `spring.cloud`, fails the rule (D-147).
- AC-BUILD-21 (M10.5): `topolith:verify` checks a hand-written descriptor's `package`, `provides`, `requires` and
  `audiences` against compiled classes; matching hand-written and generated descriptors pass. Referenced packages
  owned by another module's API descriptor on the dependency classpath require that owner's id in `requires` or
  `optional`; extra entries pass. If the root's compiled `package-info.class` carries `@TopolithModule`, its
  `requires` must equal the descriptor's `requires` (D-185).
- AC-BUILD-22 (M10.5): Each mismatched descriptor field fails `topolith:verify` with TL0066 identifying the field.
- AC-BUILD-23 (M11.2): `topolith:verify` also checks `publishes` against compiled classes, failing with TL0066 on a
  mismatch and accepting a matching declaration. Covered by `DescriptorVerificationTest.ac_build_23_*`, including
  a separately compiled API artifact and a repeated verify invocation. A disallowed event kind fails with TL0068
  (D-204), covered by `DescriptorVerificationTest.ac_evt_03_*`.
- AC-BUILD-27 (M11.4): Layering permits the guarded Modulith, Kafka and AMQP adapters in optional `topolith-events`;
  fixtures putting these dependencies in non-optional modules or Spring outside the allowed integration modules
  fail ArchUnit checks. The Cloud Stream module may also use spring-amqp, only for its Rabbit binder check (D-207).
  Without Modulith or a broker's classes, its adapter does not activate.
  Covered by `LayeringTest.ac_build_27_*`, `LayeringTest.ac_build_04_*`,
  `EventAdapterActivationTest.ac_build_27_*` and `EventModuleBuildTest.ac_build_27_*`.
- AC-BUILD-28 (M11.5): The Cloud Stream adapter lives in optional `topolith-spring-cloud` and activates only with
  `StreamBridge` present; non-optional modules have no Cloud Stream dependency.

- AC-BUILD-30 (M12.2): An ArchUnit rule rejects any runtime module dependency on `topolith-tooling` and allows the
  Maven plugin and tests to depend on it.

### R-BUILD-03 — Reference adopter

Samples contain user and payment API, module and service artifacts, plus monolith, hybrid and `none` hosts.
Implements INV-2, INV-3 and INV-5.

- AC-BUILD-08 (M4.1): Both sample modules have API, module and standalone service artifacts.

The shared topology tests are AC-TEST-05 and AC-TEST-06.

### R-BUILD-04 — Bundling

A normal Spring Boot host can depend on modules from different repositories and imports the platform BOM. Host builds
enforce Maven `dependencyConvergence` and `requireUpperBoundDeps`; CI rebuilds hosts against latest module versions.
Implements INV-7 and D-10.

- AC-BUILD-09 (M4.1): A sample host imports the platform and enforces both named Maven dependency rules.
- AC-BUILD-10 (M4.2): The latest-modules CI job rebuilds each host after a module publication.

### R-BUILD-05 — User documentation

Provide getting-started, legacy adoption checklist and configuration reference documentation; examples match tests.
The checklist describes the seven steps in RFC 0001 §4.3. The pages form a MkDocs site under `docs/site/`, built in
strict mode on every pull request and published to GitHub Pages from `main` (D-73). Implements P-5, D-6 and D-73.

- AC-BUILD-11 (M4.3): Getting-started, all seven legacy adoption steps and configuration reference are present.
- AC-BUILD-12 (M4.3): Each documentation snippet matches a test.
- AC-BUILD-16 (M4.5): The documentation site builds in strict mode, includes every user guide page and diagnostic code,
  and deploys from `main`.
- AC-BUILD-24 (M10.6): The documentation site explains JVM AOT and native builds, recorded topology and drift, generated
  sets and hints, `topolith:verify`, and the refresh and service-id restrictions of R-AOT-01, and includes the TL0063 to
  TL0066 diagnostic entries in `docs/site/docs/diagnostics.md`.
- AC-BUILD-32 (M15.2): The documentation site describes Kubernetes Service and Helm values output and TL0092, and
  its roadmap lists the 0.2.0 release scope (R-TOPO-05, D-210).
- AC-BUILD-33 (M19.3): The legacy-adoption guide explains `topolith:adopt` report, apply, history SQL and fail-on,
  keeps all seven steps (AC-BUILD-11) and links the data-ownership page and the legacy pilot. The roadmap lists
  module configuration files, the adopt goal, data-ownership checks and the pilot under 0.3.0 and omits 0.3
  from "What comes after" (D-298).

### R-BUILD-06 — Publication and compatibility

Publish Apache-2.0 artifacts as `io.github.rey5137:topolith-*` to Maven Central. Public types are `@Incubating`
until 1.0. A release has a changelog and signed artifacts. Implements D-1.

- AC-BUILD-13 (M4.4): A release dry run produces signed artifacts with the specified coordinates and license.
- AC-BUILD-14 (M4.4): The release workflow targets Maven Central and includes the `0.1.0` changelog.
- AC-BUILD-15 (M4.4): Public types carry `@Incubating` before 1.0 (the Maven plugin's `VerifyMojo` included, M10 gate).
- AC-BUILD-25 (M10.6): The `0.1.0` changelog describes native and AOT support; D-209 tags and publishes it
  (D-184, D-209).
- AC-BUILD-31 (M15.2): The `0.2.0` changelog covers the extraction report, test call recording, topology as
  configuration and Kubernetes Service and Helm values output. The release bundle check defaults to the POM revision.
- AC-BUILD-34 (M19.3): The `0.3.0` changelog covers module configuration files, the `topolith:adopt` goal,
  data-ownership checks and the legacy pilot. It lists the known limitations of adoption, data ownership and module
  configuration. The release bundle check targets 0.3.0 by default at this release (D-298).
- AC-BUILD-35 (M19 gate): Before publishing a release tag, the release workflow requires an exact
  `## [<version>] - YYYY-MM-DD` heading in `CHANGELOG.md` with a valid calendar date. The version includes any
  prerelease suffix. An `Unreleased` heading for that version fails the gate.
- AC-BUILD-36 (post-0.3.0 docs): The docs site's install snippets and released-version statements on the home,
  API stability and getting-started pages name the newest dated `CHANGELOG.md` release.
- AC-BUILD-37 (post-0.3.0): The release workflow publishes automatically and waits until Central reports the
  deployment published, within the release job's timeout (D-300). It requests only the required checksums (D-303).
- AC-BUILD-38 (M20.1): The Spring modules, tooling and Maven plugin use resolvable class names. Conditions
  require exact properties, other keys require exact properties or groups, and concatenated or dot-terminated
  prefixes must match supported metadata without error-level deprecation. Explicit exceptions have reasons and must
  still be needed.
  Empty module scans, missing sentinel names and obsolete names fail the check (`NameContractTest.ac_build_38_*`).
- AC-BUILD-39 (M20.3): Maven only stages the signed zip. Both dry runs verify it. Only the guarded publish step
  receives Central credentials and uploads the exact bytes it rechecks. A failed check sends no request (D-311).
- AC-BUILD-17 (M7 gate, M9.5): No class outside `topolith-spring-boot`, `topolith-spring-test`,
  `topolith-spring-cloud`, `topolith-spring-cloud-gateway` and `topolith-events` depends on
  `io.github.rey5137.topolith.spring.boot.internal`; a fixture that does fails the layering rule (D-109, D-147).
  Spring AOT generated classes in a host are exempt: they may reference the `Recorded*` records, a contract with
  generated code only (D-188).

**Dating the 0.3.0 release.** Replace `## [0.3.0] - Unreleased` with `## [0.3.0] - YYYY-MM-DD` using the
release date. In the same change, switch the `[Unreleased]` comparison base from `v0.2.0` to `v0.3.0` before
tagging the release.

### R-BUILD-07 — Invariant changes

An architectural invariant is changed only through an accepted RFC. Implements INV-10 and the invariant rule in
`SPEC.md` §2. This process rule has no automated AC.
