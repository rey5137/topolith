# 92 — Decisions and open questions

What this file is for: the rationale behind each design choice (`D-n`) and the questions still open for the project
owner (`Q-n`). Rules live in the child specs; this file says why. A later decision replaces an earlier one by marking it
`Superseded by D-n`, never by editing it away.

---

## Decisions

| Id | Decision | Rationale | Source |
|---|---|---|---|
| D-1 | The project is named **Topolith**; the Maven groupId is **`io.github.rey5137`** | Names the idea (topology + monolith). Name check on 2026-11-24: nothing on Maven Central, npm, PyPI or crates.io; no software product or trademark found; `topolith.dev` and `topolith.com` belong to others, so a domain-based groupId isn't available, and the GitHub namespace needs no domain. | RFC 0001 §11; Q-1 (answered) |
| D-2 | An internal contract call runs with **`NOT_SUPPORTED`** at the boundary: the caller's transaction is suspended and the callee's own `@Transactional` decides. A call made inside an active transaction emits a warning metric. | Matches remote behaviour exactly. `REQUIRES_NEW` forces a transaction a remote callee might not open and holds two connections at once (pool starvation). | RFC 0001 §6, §11 |
| D-3 | The contract interface carries **`@HttpExchange`** by default; a separate HTTP interface stays supported (amended by D-53: the `@RestController` implements the contract) | `*-api` needs only `spring-web` annotations, not MVC. Spring MVC maps `@HttpExchange` on a `@RestController` implementation (Framework 6.1+), so one interface serves client and server and they can't drift. | RFC 0001 §5, §11 |
| D-4 | Boundary and data-ownership checks **`fail` by default**; an adopted legacy repo starts from an ArchUnit **frozen baseline** that can only shrink | New code stays clean; old code starts green and only improves. Noisy, unranked violations kill adoption (Packwerk retrospective). | RFC 0001 §8, §11 |
| D-5 | **Native images are out of 0.1.** Mode resolution stays deterministic from configuration so AOT works later; the AOT guard (INV-9) arrives in 0.2. Amended by D-170 and D-184: native ships in 0.1.0 | Not on the critical path; the design already allows it | RFC 0001 §9, §11 |
| D-6 | **No in-JVM isolation of unmodified services** (child contexts). Legacy services join through the adoption checklist and are consumed `external` until then. | A child context sees every parent bean, so legacy auto-config silently uses the host's infrastructure; servlets can't be added after the host server starts; classpath-root resources shadow each other; one classpath forces one library version on all. | RFC 0001 §12 rows 1–2 |
| D-7 | **Inclusion-based activation:** the host scans only its own package; an import selector imports internal modules (D-30; first written as a registrar) and an `AutoConfigurationImportFilter` drops non-internal modules' auto-configurations; migrations live under `db/modules/<id>` (path amended by D-32) | Component-scan exclusion misses auto-configurations, `@Import`, entity scanning and Flyway's merged migration path, breaking INV-2 | RFC 0001 §12 row 3 |
| D-8 | **Modes are explicit in hosts** (INV-3); only a standalone `*-service` defaults its own module to `internal` | A transitive dependency on an implementation JAR must never activate a module silently | RFC 0001 §12 row 6 |
| D-9 | The descriptor is **generated** from `@TopolithModule` on `package-info.java` by an annotation processor; a hand-written one is verified against the bytecode in the build | Hand-written package lists drift on refactoring; `.properties` has no trailing comments | RFC 0001 §12 row 7; Amended by D-19 |
| D-10 | **Baseline:** Java 21, Spring Boot 4.2, Spring Framework 7; Spring Cloud 2026.0 only for discovery | Current GA lines at project start; HTTP service groups and their LoadBalancer configurer need Framework 7 / Boot 4 | —; Amended by D-20 |
| D-11 | **A mode change needs a restart.** If an `EnvironmentChangeEvent` (Spring Cloud `/actuator/refresh`, a Config Server push) changes any `topolith.modules.<id>.mode`, Topolith logs a `TLnnnn` warning that names each changed module with its running and requested modes, and the actuator endpoint reports a restart as pending. The running topology does not change. | INV-9 fixes the topology at context refresh, because a mode decides which bean definitions, auto-configurations, entities and migrations exist, and `@RefreshScope` can only rebuild beans that already exist. Ignoring the change without a word would break INV-4. Switching to `internal` after a restart still needs the implementation JAR on the host's classpath (P-3). | INV-4, INV-9 |
| D-12 | **An `external` module's endpoint settings can change on refresh.** On an `EnvironmentChangeEvent` that changes `remote.url`, timeouts, or retry or circuit-breaker settings, Topolith rebuilds that module's HTTP service group client. Calls already in flight finish on the old client. Changing between `remote.url` and `remote.service-id` changes the module's wiring, so it is treated like a mode change and gets the D-11 warning instead. | These settings aren't topology, so INV-9 allows them to change. Endpoints already move at runtime through `remote.service-id` and discovery, and requiring a restart to repoint a URL or adjust a timeout would gain nothing. | Q-2 (answered); Amended by D-15, D-16, D-51, D-104 |
| D-13 | Computed restart status; see below | Avoid stale mode status | Q-3 (answered) |
| D-14 | Keep the old client on failed refresh; see below | Preserve service during a failed swap | Q-4 (answered) |
| D-15 | Rebuild on service-id changes; see below | Endpoint changes need no restart | Q-5 (answered) |
| D-16 | Defer resilience policy; see below | Keep 0.1 to mandatory timeouts | Q-6, Q-8 (answered); Amended by D-74; Superseded by D-100..D-105 |
| D-17 | Check cross-module access at startup; see below | Preserve the M3 exit | Q-7 (answered) |
| D-18 | Name the test module `topolith-spring-test` | Keep Spring imports within INV-7 | Q-9 (answered) |
| D-19 | Defer the descriptor verify goal; see below. Lifted by D-173 | Retain startup descriptor validation | Q-10 (answered) |
| D-20 | Use optional Cloud integration; see below | Isolate Cloud dependencies | Review 1, 3; owner |
| D-21 | Only internal modules are active for `requires` | External dependencies are remote | Review 6; owner |
| D-22 | Compare API-version majors at readiness; see below | Detect incompatible versions | Review 8; owner |
| D-23 | Warn when Cloud refresh integration is missing | Avoid silently ignored refreshes | Review 4; owner |
| D-24 | Warn on unreachable, non-2xx or unreadable versions; keep readiness up | Availability | Owner |
| D-25 | `<referencing class FQN> -> <referenced class FQN>`; see below | Runtime baseline | Owner |
| D-27 | Strict descriptor format with `format-version`; see below | Typos and drift fail loudly; relaxing later stays compatible | M1.1 architect review; owner |
| D-28 | One unchecked `TopolithException` carrying coded diagnostics; see below | One failure-analyzer path; exact codes in tests; warnings are values | M1.1 architect review; owner |
| D-29 | An API declaration on the api package, verified by the module build; see below | External hosts see only the API descriptor, so it must match the implementation | M1.2 architect review; owner |
| D-30 | Module activation by a non-deferred import selector; see below | Module beans must exist before Boot's conditions run | M1.3 architect pre-read; owner |
| D-31 | Mode resolution from known descriptors and explicit configuration; see below | Typos and silent activation fail loudly | M1.3 architect pre-read; owner |
| D-32 | Module persistence; see below | Flyway scans `db/migration` recursively and module beans make Boot's conditions back off | M1.4 architect pre-read; owner |
| D-33 | Internal contract agreement; see below | API and implementation contracts must agree | Owner |
| D-34 | Version mismatch warning; see below | Warn at readiness without changing availability | Owner |
| D-35 | Running topology endpoint; see below | Expose sorted running modes through optional actuator | Owner |
| D-36 | Unregistered repositories fail startup (TL0024); see below | TL0018 turns off Boot's default scan of module packages; JPA and JDBC are compensated | M1 gate architect review; owner |
| D-37 | A standalone host hosts only its own module (TL0025); see below | `topolith.standalone` exempts a module from TL0001, TL0018 and TL0019 and must not let a composed host use that | M1 gate architect review; owner |
| D-38 | `TopolithCode.defaultSeverity()`; see below | The code fixes only a default severity; the effective one is resolved later (P-2, R-VAL-04) | M1 gate architect review; owner |
| D-39 | The processor writes the lowest format-version that expresses the descriptor; see below | A format bump reaches consumers only when a provider uses a new feature | M1 gate architect review; owner |
| D-40 | External client properties map `remote.*` to Boot's service-client keys; see below | One source of truth per setting, no silent winner | M2.1; owner |
| D-41 | An external module without a usable client fails with TL0026; see below | A silent skip hid a missing starter or an unannotated contract | M2.1 review; owner |
| D-42 | A service id maps to `lb://<service-id>` in `topolith-spring-boot`; TL0009 when LoadBalancer is absent | Spring Cloud Commons already resolves `lb://` group base URLs, so no Cloud code is needed | M2.2; owner |
| D-43 | Contract exceptions cross HTTP as Topolith problems; transport failures become `ModuleUnavailableException`; TL0027 for exceptions that cannot cross; see below | INV-6 without silent fallbacks (INV-4); relaxing later stays compatible (D-27) | M2.3 architect pre-read; owner |
| D-44 | Exposure is `topolith.modules.<id>.expose.enabled`, default `false` in every topology; it governs an internal module's non-audience routes; TL0003 for a module that is not internal, TL0028 on WebFlux; see below; audience methods are remapped regardless of exposure (D-138, D-139; RFC 0003 §2) | A monolith serves nothing it did not choose to; one switch, one prefix | M2.4 owner decision |
| D-45 | A caller's base URL is `remote.url` + `/<id>` (`lb://<service-id>/<id>`); contract paths are relative to it; see below | The provider's fixed prefix (D-44) is the caller's too, so a contract carries no module prefix | M2.4 owner decision |
| D-46 | Security hook: public `@Incubating` `ExposedEndpoints` and `ExposedRequestMatcher`; Topolith registers no `SecurityFilterChain`; see below | A host secures `/<id>/**` with its own chain (INV-4); Spring Security stays optional (INV-7) | M2.4 owner decision |
| D-47 | The D-2 boundary is an advisor on an internal provider bean, counted by `topolith.contract.calls.in.transaction`; see below | Makes D-2 enforceable for every caller without a proxy per call site | M2.4 owner decision |
| D-48 | A host configures one external group with `ModuleClients.configure`; see below | Explicit customization preserves Topolith settings | M2.5 owner decision |
| D-49 | An external contract may map to a separate HTTP interface; see below | Keep API contracts free of spring-web | M2.5 owner decision |
| D-50 | A refresh swaps delegates inside the group's one `RestClient`; see below | Proxies, error translation and customizers stay as built | M2.6; mechanism is the orchestrator's call, owner may revisit |
| D-51 | Error translation sees through Spring Cloud CircuitBreaker; see below | Keep INV-6 when a breaker wraps the call | M2 gate F1; amends D-12; Amended by D-102, D-104, D-105; Q-23 (answered) |
| D-52 | `ModuleClients.configure(id, customizer)` replaces `restClientBuilder`; `ModuleUnavailableException` is `@Incubating`; see below | The method returns a group configurer, and every public type is incubating until 1.0 | M2 gate N1, N2; amends D-48 and D-43 |
| D-53 | The contract's server-side implementation is the module's `@RestController`; see below | A service-only implementation uses a D-49 separate HTTP interface | M2 gate F2; amends D-3 and RFC 0001 §5 |
| D-54 | INV-1 allows the types of `io.github.rey5137.topolith.contract` in business code; see below | Contract exceptions are Topolith types a module must throw and catch | M2 gate F4; amends INV-1; Q-20 |
| D-55 | INV-6's "same exception types" covers declared contract exceptions and `ModuleUnavailableException`; see below | Undeclared exceptions are outside the guarantee in 0.1 | M2 gate F5; amends INV-6; Q-22 |
| D-56 | `TopolithArchitecture` derives its ArchUnit rules from descriptors; see below | One descriptor-driven source of boundary rules | M3.1 owner decision |
| D-57 | `verifyFrozen` and `TopolithBaseline.generate` freeze and write the baseline; see below | Adopted repos need a frozen, shrinking baseline | M3.2 owner decision |
| D-58 | A malformed packaged baseline fails with TL0030; see below | Invalid freeze data must not silently weaken startup checks | M3.3 owner decision |
| D-59 | Module code may depend only on Topolith annotation and contract packages; see below | Prevent topology-dependent business behavior | M3.3 owner decision; closes Q-20 |
| D-60 | Host scans covering internal modules fail TL0018; module beans making auto-configuration back off fail TL0031; see below | Avoid duplicate registration and silent default replacement | M3.3 owner decision; closes Q-14 |
| D-61 | Non-internal module entries in management imports fail TL0007; see below | Close activation paths outside the imports filter | M3.3 owner decision; answers Q-13 in part |
| D-62 | Test modes use annotations or explicit properties with a per-module mock server; see below | Exercise both activation and external calls | M3.4 owner decision |
| D-63 | A baseline and the startup scan belong to the class-path root holding the module descriptor; see below | One owner per baseline; test roots and other JARs neither add violations nor waive them | M3 gate owner decision; amends D-25, D-57, D-58 |
| D-64 | Stable architecture rule names; see below | The freeze store is keyed by the description; position and prose are not a stable key | M3 gate owner decision; amends D-56, D-57 |
| D-65 | The mock server serves but does not record the readiness version check; see below | Deterministic `requests()` without a public readiness hook | M3 gate; owner |
| D-66 | The sample `none` host is a payment host: it bundles both module JARs with `payment` internal and `user` = `none` (RFC §4.2's `payment-host`); the shared payment tests pass there and AC-TEST-06 checks that `user` leaves no beans, routes, tables or auto-configurations | One `none` topology that is also a deployable shape, and the trace check runs against real module JARs | M4.1; owner |
| D-67 | In M4.1 the hybrid host (`user` internal, `payment` external) tests against `payment-service` started in the same JVM as a second Boot context on a random port, reached over real HTTP at the fixed `url`; M4.2 replaces this with Testcontainers and Consul and drops the test-scope `payment-service` dependency (its JAR puts the payment module on the host's test classpath; `HybridPaymentTest` asserts it leaves no trace) | Real HTTP and no mock before the container harness exists | M4.1; amended by D-69 |
| D-68 | `topolith-bom` is the platform: besides the Topolith modules it imports `spring-boot-dependencies` and `spring-cloud-dependencies` at the baseline versions (D-10, D-20), so an adopter importing only it gets Boot, Cloud and Topolith versions. The sample hosts do not inherit `topolith-parent`: their host parent (`samples/hosts/pom.xml`) has no parent, imports only the BOM and enforces `dependencyConvergence` and `requireUpperBoundDeps`; its literal `revision` is checked against the reactor's by `ac_build_09_*` | Hosts then build exactly like an outside adopter (RFC §4.1/§4.4), and AC-BUILD-09 is load-bearing: without the BOM import no host dependency resolves | M4.1 fix round 1; owner |
| D-69 | The M4.2 hybrid end-to-end tests run `payment-service` as its Boot exec JAR in an `eclipse-temurin:21-jre` Testcontainers container; `maven-dependency-plugin:copy` puts that JAR in the host's `target/`, so neither `payment-service` nor the payment module is on the test classpath. The fixed-URL test maps the container's 8081 to a free host port. The Consul test runs `hashicorp/consul`, registers `payment-service` with `hostname=localhost`, the mapped host port, no health check; the host turns off catalog-watch and its own auto-registration, and reaches it through `remote.service-id` and `lb://` (D-42); the host keeps the fixed `url` default (D-8, INV-4). The tests need `package` or later (the JAR copy runs in `process-test-resources`, after `payment-service` is packaged) and Docker; missing either fails them instead of skipping | Real transport in both modes with no in-JVM leakage (INV-2), and a skipped end-to-end test would hide a broken harness | M4.2; amends D-67 |
| D-70 | A `latest-modules` CI workflow triggers on `workflow_dispatch`, a published release and a push to `main`; on JDK 21 it installs the reactor without `samples/hosts` and its children, then rebuilds the hosts alone with `-U -f samples/hosts/pom.xml verify`, as an outside adopter would. `.github/scripts/test_latest_modules.py` asserts the triggers, the JDK, the host exclusions and their order | Hosts must keep building when modules release independently (R-BUILD-04, AC-BUILD-10) | M4.2; owner |
| D-71 | User documentation lives in `docs/guide/` (`getting-started.md`, `legacy-adoption.md`, `configuration.md`), linked from `README.md`. Every qualifying fenced block in `docs/guide/*.md` is preceded by `<!-- snippet: <repo-relative path>#<tag> -->` pointing at a `snippet:start <tag>` / `snippet:end <tag>` region in a file in a sample Maven module (`samples/**/src/test/`, `samples/**/src/main/`, or `samples/**/pom.xml`, all built by `./mvnw verify`). `.github/scripts/test_docs.py` verifies the three pages, RFC §4.3's seven adoption steps parsed from `rfc/0001-architecture.md`, configuration keys, snippet equality, and R-CAT-03 mode and restart-pending meanings parsed from `docs/spec/reference/90-catalog.md` | Keeps user documentation and examples mechanically in sync with sample modules and the catalog vocabulary (R-BUILD-05, AC-BUILD-11, AC-BUILD-12, AC-CAT-01) | M4.3; owner |
| D-72 | Maven Central publishing uses the **Central Portal** via `org.sonatype.central:central-publishing-maven-plugin` (`0.12.0`, `publishingServerId` `central`, `autoPublish` `false`) in a root `release` profile alongside `maven-source-plugin` (`jar-no-fork`), `maven-javadoc-plugin` (`jar`, `doclint` `all,-missing`) and `maven-gpg-plugin` (`sign`, `bc` signer reading `MAVEN_GPG_KEY` / `MAVEN_GPG_PASSPHRASE`), with `flattenMode` `ossrh` so flattened POMs keep Central-required metadata. The published artifacts are `topolith-parent`, `topolith-bom`, `topolith-core`, `topolith-spring-boot`, `topolith-spring-cloud`, `topolith-processor` and `topolith-spring-test`; all `samples/` artifacts are excluded via `excludeArtifacts`. `.github/workflows/release.yml` runs on `v*` tags (validating `${GITHUB_REF_NAME#v}` against `^[0-9]+\.[0-9]+\.[0-9]+(-[A-Za-z0-9.]+)?$`, verifying the tagged commit is an ancestor of `origin/main` via `git fetch origin main` and `git merge-base --is-ancestor "$GITHUB_SHA" origin/main`, and verifying `CHANGELOG.md` has `## [<version>]`) and `workflow_dispatch` (`dry_run`, default `true`, adding `-DskipUpload=true`; a non-dry run requires a `refs/tags/v*` ref); its job runs in the `maven-central` environment and reads that environment's secrets `CENTRAL_USERNAME`, `CENTRAL_TOKEN`, `GPG_PRIVATE_KEY` (ASCII-armored) and `GPG_PASSPHRASE`, the names the owner's other release workflows use). CI's `release-dry-run` job signs a `0.1.0` dry-run bundle in `target/central-staging` with a throwaway key and verifies coordinates, `.asc` signatures, `.md5` and `.sha1` checksums, Apache-2.0 license and sample exclusion with `.github/scripts/check_release_bundle.py`. Every public top-level type across all published modules (including `topolith-processor`, which depends on `topolith-core`) carries `@Incubating`, enforced by `IncubatingTest` | Automates Central Portal staging and verification without slowing default builds, keeps `0.1.0` publication manual in the Portal UI (superseded by D-300), and enforces the pre-1.0 `@Incubating` contract across all published modules (R-BUILD-06, AC-BUILD-13, AC-BUILD-14, AC-BUILD-15) | M4.4; owner |
| D-73 | The user documentation is a MkDocs Material site in `docs/site/` (`mkdocs.yml`, pinned `requirements.txt`, `docs/` as `docs_dir`, `site_dir` `../../target/docs-site`, `strict: true`, `site_url` `https://rey5137.github.io/topolith/`). The three guides moved from `docs/guide/` to `docs/site/docs/guide/`, which supersedes D-71's location only: D-71's snippet rule now covers every page under `docs/site/docs/` that carries a `<!-- snippet: ... -->` marker (mermaid fences need none). The home page shows `docs/site/docs/assets/banner.png` under its H1, and so does `README.md`. Pages are written for users and carry no `R-*`, `AC-*`, `INV-*` or `D-*` ids; the diagnostics page lists every `TLnnnn` code of `reference/90-catalog.md`. CI's `docs-site` job runs `mkdocs build --strict` on every PR, and `.github/workflows/docs.yml` deploys `target/docs-site` to GitHub Pages on a push to `main` that touches `docs/site/**` (or by `workflow_dispatch`). `.github/scripts/test_docs.py` checks the strict setting, nav completeness, the code set, the workflows and the banner | One copy of each user page, built by a check that fails on a broken link, an orphan page or a missing code (R-BUILD-05, AC-BUILD-16) | M4.5; owner |
| D-74 | **0.1.0 grows to M8.** 0.1.0 also carries RFC 0001 §10's "0.2: Parity and loopback" row: the §6 parity rules, `loopback` mode, the by-value proxy, latency and fault injection and the mode matrix (M5), Observation tags, context propagation and outgoing authentication (M6), plus the retry, circuit-breaker and idempotency work D-16 deferred (M7); M8 hardens and publishes (publishing moved out of M8 by D-133). Amends R-ROAD-01, R-ROAD-02, the 0.1 exclusions and the RFC coverage table of `delivery/62`, and D-16's "beyond 0.1" (M7.1 writes the rules that replace it). RFC 0001 is unchanged: its §10 rows still name the original release order | 0.1.0 is not yet published, and parity before extraction (INV-6) is what sets Topolith apart from Spring Modulith alone; shipping it later would make the first release the one without it | Owner, 2026-11-26 |
| D-75 | **A loopback module is internal for activation; its callers get an HTTP client.** It is imported, persisted, migrated and checked exactly as an internal module, and INV-2's module that contributes nothing is one that is neither `internal` nor `loopback`. Topolith registers an HTTP service group `<id>` for its provided contracts, as for an external module, and registers each provider bean that implements a provided contract as a non-default candidate, so a by-type injection of the contract resolves to the client alone; the provider is not a second provider for TL0005. Amends INV-2's wording (R-MODE-06, R-EXT-09) | RFC 0001 §3.2 defines loopback as "the module runs in-process" with every call through real HTTP; the module must be activated to serve the calls, and both the bean and the client implement the contract, so one of them has to stop being a by-type candidate without a `@Primary` or a fallback (INV-4). Keeping the provider a bean keeps its routes and R-EXT-07's boundary | RFC 0001 §3.2; M5.1; Amended by D-81 |
| D-76 | **Loopback serves the module's routes on the host's own server and is allowed in any host.** Its routes are mapped under `/<id>` as for an exposed module whatever the `expose.enabled` default, and an explicit `false` fails with TL0003. The base URL is the started servlet server's local port under `server.address` (a wildcard becomes `localhost`, an IPv6 address is bracketed) and the context path; a call before the server listens raises `ModuleUnavailableException` with D-55's kind `connection failure`, as for a remote that is not listening. No listening servlet server (a non-web application, a `MOCK` test environment, `server.port=-1`) or a server that uses SSL by Boot's resolved setting (`server.ssl.bundle` included) fails with TL0026; a reactive application fails with TL0028. Topolith adds no code and logs no warning for loopback outside tests | The calls need a real route and a real port; a `MOCK` environment has neither, so failing names the fix (`RANDOM_PORT`). Plain HTTP keeps the client free of trust-store setup. A host cannot be told apart as test, development or production reliably, and the mode is written explicitly per module (INV-3), so a warning would only add noise to every test run. Reusing TL0026 ("no usable client") and TL0028 ("no exposure support") keeps INV-10 without new codes. A loopback-only failure kind would be an observable difference between modes (INV-6), so none is added; checking SSL by Boot's resolved setting catches a host that sets only a bundle at startup rather than on every call | M5.1; Amended by D-82 |
| D-77 | **A loopback module's client settings are restart-only.** A refresh changing its timeouts, `remote.http-interface` or `loopback.*` keys is not applied; it logs TL0010 naming the module and the key and marks restart pending until the key again matches its running value; a mode change to or from `loopback` is a mode change (D-11, TL0010). R-VAL-04 reads no remote version for a loopback module | The client targets the host itself, so there is no endpoint to repoint at runtime; fault and latency settings are test inputs fixed per context. Topolith already watches `EnvironmentChangeEvent` for its own keys, so ignoring the change silently would be weaker than R-MODE-05; TL0010's meaning ("a refreshed change needs a restart") covers it. The provider is on the host's classpath, so its own descriptor is the version to compare | M5.1 |
| D-78 | **Fault injection lives in the loopback client.** Keys `topolith.modules.<id>.loopback.latency`, `fault.rate`, `fault.kind` (`connection-failure`, `unavailable`, `timeout`) and `fault.seed`. A fault is raised as the transport failure it stands for and goes through R-EXT-04's translation, so it surfaces as `ModuleUnavailableException` (D-55) with the real kind; latency is added after the provider answers and counts against the read timeout. Failing calls are drawn in call order from a sequence fixed by the seed; `topolith-spring-test`'s listener restarts each loopback module's sequence in `beforeTestMethod` (through an internal-package method, not public API), and without it the sequence runs once per context; concurrent calls draw in no defined order. Any `loopback.*` key on a module that is not loopback, an unknown key or an invalid value fails with TL0003 (R-EXT-10) | Faults that take the real translation path test the caller's handling of what production would raise, not of a test-only exception. A `timeout` fault runs the provider, as a real read timeout may have, which is the case idempotency (M7) has to handle. A seed makes a failing run reproducible, and restarting it per test method keeps a method's failing calls the same whether it runs alone or after others sharing a cached context; deciding per context now and per method later would change which calls fail in adopters' seeded tests. Ignoring the keys on another mode would hide a test that does not test what it says (INV-4) | RFC 0001 §3.2, §6; M5.1 |
| D-79 | **The by-value proxy detects and fails, and is opt-in per test.** RFC 0001 §6's "mutation proxy" is this proxy. `@TopolithByValue` (or the builder's `byValue()`) wraps an internal module's contract beans; arguments and results cross as JSON copies made with the mapper the module's HTTP client would use. It fails with an `AssertionError` when the provider changes an argument during the call, changes an argument copy it kept or an object it returned after the call (both kept and checked at the next call and at the end of the test method), or a value does not survive the round trip; a listener fails the test method even when the code under test catches the error. Declared exceptions are rebuilt as the caller's translation rebuilds them. A caller changing its own original argument or its own copy of a result is not a failure (Q-25); a change on another thread after the test method ends is not seen. `@TopolithByValue` without a JSON HTTP message converter fails context load with `IllegalStateException`, and the proxy never wraps a mock. Opt-in does not yet meet P-2's "on unless relaxed to `warn`" (Q-26); the opt-in is superseded by D-119 (R-TEST-04) | Copying alone would hide the hazard in tests while production internal mode keeps sharing objects; failing names it. Using the HTTP client's mapper makes the copy what external mode would send. An `AssertionError` that a listener also records cannot be swallowed by a `catch (RuntimeException)`. Opt-in keeps existing internal-mode tests unchanged: a default-on proxy would break every test of an internal-only, non-web host (no JSON converter) and wrap `@MockitoBean` contract beans; the matrix turns it on where parity is the point. A provider that keeps an argument and changes it later would change the caller's object in internal mode, so kept arguments are checked as kept results are | RFC 0001 §6; M5.1 |
| D-80 | **The mode matrix is a shared abstract test class with one subclass per mode.** Each subclass selects its mode through R-TEST-01's helper or its host's configuration; `topolith-spring-test` ships no three-placement matrix runner. D-161 adds the narrower internal/loopback servlet helper. The samples run `samples/payment-tests`' payment tests internal under the by-value proxy and loopback in the monolith host, and external in the hybrid host (R-TEST-05) | The sample matrix keeps a Spring test context fixed per concrete class; subclasses reuse Spring's context cache and the shape the samples already use (R-TEST-03) | M5.1 |
| D-81 | **In loopback the provider stays a default candidate; a resolver hides it from callers outside the module.** Topolith installs a delegating `AutowireCandidateResolver`, only when a loopback module exists, that excludes the provider bean from a dependency typed as one of the module's provided contracts at an injection point outside the module's `package`, and the group's client from such a dependency inside it (package = module, for production code too, D-85). Callers outside the module, the host included, get the HTTP client; the module's own injections of its contract, injections of the provider's concrete class and collections of its other interfaces get the provider. Amends D-75's mechanism and R-MODE-06 "Callers" | A non-default candidate is skipped by every unqualified by-type injection whatever the requested type (Spring's `QualifierAnnotationAutowireCandidateResolver`), so concrete-class injections inside the module would fail without a TL code and a `List<Spi>` the provider also implements would lose it silently (INV-4); the module's own calls to its contract would leave its transaction, unlike internal mode or its real service deployment. A resolver is a standard extension point (INV-8). Failing every provider with another interface would make loopback unusable for many modules, and `@Fallback` falls back silently | Architect review, M5.1; owner |
| D-82 | **The loopback base URL includes the dispatcher servlet path.** It is `http://<host>:<port><context-path><servlet-path>/<id>`, where `<servlet-path>` is the path of Boot's resolved `DispatcherServletPath` (`spring.mvc.servlet.path`), empty for `/` or when Boot registers none. Amends D-76 (R-MODE-06, AC-MODE-43) | A module's routes are served by the `DispatcherServlet`, so a host that maps it under `/api` serves them at `/api/<id>/...`; leaving the path out would make every loopback call a 404 from the host's own server with no startup check to catch it. Reading Boot's resolved path follows the setting the server itself uses | M5.3 review; owner |
| D-83 | **`Topology.internal()` means internal for activation; `ModuleClients` customizes external and loopback groups.** `Topology.internal()` returns the ids of the `internal` and `loopback` modules, the modules whose implementation runs in the host, and `Topology.idsOf(Mode)` tells the two apart. `ModuleClients.configure(<id>, ...)` accepts an external or a loopback module; any other mode fails with TL0003 naming `mode=external or loopback` (R-MODE-06, R-EXT-06) | D-75 makes loopback internal for every activation path, so every caller of `internal()` (imports, scans, entities, migrations, boundary and persistence checks) needs the loopback ids too; keeping the name avoids a second, easily missed accessor. A loopback module's callers get the same group client as an external module's (R-EXT-09), so its customization applies the same way | M5.3 review; owner |
| D-84 | **D-81's resolver covers injection points; other lookups of a loopback contract are ambiguous by design.** `getBean(Class)` of a loopback module's provided contract fails with Spring's `NoUniqueBeanDefinitionException`, `getIfUnique()` returns null, and `getBeansOfType` returns provider and client. Code outside the module injects the contract or looks the client up as `<id>#<interface>`; a lookup by the provider's bean name still returns the provider. A loopback provider that is `@Primary` or carries `@Priority` (also inherited from a superclass) fails with TL0003, and a provider declared through an interface-typed `@Bean` return is checked by its declared type only, because Spring would pick it for a by-type lookup. A loopback group carries the placeholder base URL `http://localhost/<id>` (AC-MODE-53) so Spring Cloud LoadBalancer's group configurer leaves it alone, and only a user-set Boot `base-url` is TL0003. Amends D-81, D-77 (a refreshed `remote.url` or `remote.service-id` logs TL0010) and R-MODE-06 "Callers" | Programmatic lookups do not consult `AutowireCandidateResolver`, and the only standard way to make them unique is `@Primary`/`@Priority`/`defaultCandidate`, which INV-4 and D-81 rule out. A primary provider would hand an outside caller the in-process bean silently (INV-6). Without the placeholder, the load balancer treats the host `localhost` as a service id and every loopback call fails | M5 gate |
| D-85 | **"Inside the module" is the module's package, for production code and tests alike; a test class there fails with TL0032.** D-81's resolver decides by the declaring class's package, so a production caller in a loopback module's package gets the provider: package = module, by design. `topolith-spring-test` fails a test class whose package is a loopback module's package or a subpackage (a nested class included) with TL0032 naming the test class and the module, and does not fail one in a sibling package that shares a name prefix or in an `internal`, `external` or `none` module's package. The check runs for each test class when its instance is prepared, not in the context customizer. The resolver is unchanged. The `@MockitoBean` and `@MockitoSpyBean` of a loopback contract also reach the client (AC-TEST-19): `LoopbackConfiguration.Startup` is `PriorityOrdered`, so the resolver is installed before Spring's bean-override post-processor chooses by type. Overriding by the provider's bean name still targets the provider (D-84) (R-MODE-06, R-TEST-05) | A test class under the module's package would silently get the provider, so its "loopback" run would not cross HTTP, a false green for parity (INV-4 spirit, INV-6); failing names the fix, and silently treating the test as outside would hide a rule that production code follows. The cached context is shared by test classes of other packages, so a customizer check would run for the first class only. Installing the resolver after the override post-processor made a by-type override of a loopback contract fail with "found 2 beans" | M5 gate; owner |
| D-86 | **One `topolith.module.call` observation per contract call, on the caller's side.** External and loopback calls are observed around the group's client call (after R-EXT-04's translation, R-EXT-10's injection inside it); internal calls by an advice on the provider bean in front of R-EXT-07's boundary, installed with or without a transaction manager. A loopback provider gets no advice, and an exposed internal provider's handler invocation for a module-route request is not observed: Topolith marks the request with its handler when route handling starts, and the advice checks the mark before any stack walk; calls the handler makes are observed. The call runs in the observation's scope, so Spring's `http.client.requests` is its child; trace headers are Micrometer Tracing's (R-EXT-11, AC-EXT-42, AC-EXT-45, AC-EXT-46) | Only the caller's side exists in every mode: in internal mode caller and provider share one call, and in external mode the provider is another process, so a provider-side observation would count a loopback call twice and leave the external caller's metrics without it. An exposed internal module's route handler is the advised provider bean, and its stack holds only container and Spring frames, so without the mark the provider host would record a second, `_host`-tagged observation of a call its caller already counted (M6.1 review). Nesting under the caller's observation keeps Spring's HTTP observations as children rather than siblings, and W3C trace propagation is already Micrometer Tracing's job (RFC 0001 §2: only Micrometer Observation, no custom protocol) | M6.1, 2026-11-27 |
| D-87 | **Keys: `module.id`, `module.mode`, `caller.module`, `contract`, `method` and `exception`, all low-cardinality; span name `<module.id> <contract simple name>.<method>`.** `contract` is the contract's fully qualified name and `method` its method name. `exception` is `none`, the simple name of the declared class the caller receives (R-EXT-04's declared class: the thrown class in an api package, else its nearest non-abstract superclass there), or `undeclared`. The observation's error is the exception the caller receives (R-EXT-11, AC-EXT-42, AC-EXT-44) | Contract and method are bounded by the code, and per-method latency is the metric a module call needs, so they are low-cardinality. Normalising `exception` to the declared class gives the same value in every mode, since external mode rebuilds a subclass as its declared ancestor and leaves an undeclared exception's type unspecified (INV-6, D-43); Micrometer's own `error` tag, added by its meter handler from the thrown class, can differ for those two cases (Q-30). A span name carrying the module and method reads well in trace views and is the same in every mode | M6.1, 2026-11-27 |
| D-88 | **`caller.module` comes from a stack walk; a caller outside every module is `_host`; a module's call to its own contract is not observed.** The nearest frame whose class lies in a known module's package (D-85, longest package) names the caller; frames of the JDK, Spring, Micrometer, Topolith's library packages, Mockito, Byte Buddy, the servlet containers (Tomcat, Jetty, Undertow) and generated proxies are skipped, and the first other frame, or none, is host code; a frame in the called contract's own package, such as a default method running on a client proxy, counts as the called module, so the calls it makes are self-calls and only the outer call is observed (INV-6). The walk runs only when the observation is not a no-op (R-EXT-11, AC-EXT-43) | The alternative, a per-caller client or proxy chosen at each injection point, would change bean identity, break D-84's lookups and the AC-TEST-19 mocks, and still miss programmatic lookups; a bounded walk with `StackWalker` costs microseconds, small next to an HTTP call and paid in internal mode only when observing. Module packages are checked first because modules may live under a library-like prefix. A fixed `_host` value keeps the key present in every mode, and no module id can start with `_` (D-27). Self-calls exist only in internal mode, since loopback gives the module's own code the provider (D-81), so observing them would break parity | M6.1, 2026-11-27 |
| D-89 | **The observation convention is public in 0.1.0; there is no Topolith switch and no registry means no-op.** `ModuleCallObservationConvention`, `ModuleCallContext` and `DefaultModuleCallObservationConvention` are `@Incubating` in `io.github.rey5137.topolith.spring.boot.observation`; one host bean replaces the default, a registry's `GlobalObservationConvention` applies as Micrometer defines, and two beans fail with TL0033. Without an `ObservationRegistry` bean nothing is observed; a host turns observation off with an `ObservationPredicate` or Boot's `management.observations.enable.*`. A `final` handler provider of an internal module fails with TL0029 whether or not a transaction manager or an `ObservationRegistry` bean exists; this amends D-47 `ModuleCallContext`'s constructor, `setCallerModule` and `setException` are public only because `ModuleCallObserver` is in another package; they are for Topolith only and may change without notice (owner, 2026-11-27) (R-EXT-07, R-EXT-11, AC-EXT-16, AC-EXT-46, AC-EXT-47) | This is the pattern Spring's own observations follow, so a host renames or adds keys the way it already does for `http.server.requests`. Micrometer Observation comes with Spring Framework, so only the registry bean decides; a second Topolith switch would duplicate Micrometer's. Two conventions would pick a winner silently (INV-4). The advice needs the same class proxy as R-EXT-07's boundary, and a registry exists in nearly every actuator host, so making TL0029 depend on which beans exist would only let a test host without actuator or a datasource pass a provider that production rejects. An interface proxy would hide the handler's routes, and skipping its observation would break INV-6 | M6.1, 2026-11-27 |
| D-90 | **MDC values cross as one `Topolith-Mdc-<key>` header per key listed in `topolith.context.mdc-keys`.** The list is host-wide and empty by default; values are UTF-8 and percent-encoded (RFC 3986 unreserved characters kept); an encoded value is at most 1024 characters, and a longer MDC value is not sent and logs TL0035 naming only the key. The provider matches header names case-insensitively against its own list and stores the listed spelling, and for the call removes every listed key the request does not carry, even one a server filter put (owner, 2026-11-27). Keys are letters, digits, `.`, `_` and `-` starting with a letter or digit, at most 16, distinct ignoring case, and need SLF4J; anything else fails with TL0034. A malformed or over-long inbound header answers 400 without calling the provider. Trace and baggage propagation stay Micrometer Tracing's (R-EXT-12, AC-EXT-48, AC-EXT-50 through AC-EXT-52) | An explicit list sends nothing a host did not choose, since MDC often holds values not meant to leave the process; a header per key is readable in access logs and bounded per key. HTTP header names are case-insensitive and HTTP/2 lowercases them, so the provider's own list restores the case, and keys differing only in case would collide. Percent-encoding carries any MDC string in a header value without charset ambiguity. Micrometer Tracing's baggage needs a tracer, which Topolith does not require; Micrometer context-propagation's accessors move values between threads, not processes, and hold objects rather than strings (Q-29). A value is dropped with a warning rather than truncated, because a truncated value would differ from internal mode silently. Clearing an unsent key gives the provider the null an internal provider sees (INV-6); keeping a server filter's value would differ by mode | M6.1, 2026-11-27; owner |
| D-91 | **The tenant crosses through a small `TenantContext` SPI as `Topolith-Tenant`, and the provider restores MDC and tenant after the request.** `TenantContext` (`current()`, `open(request)` returning a `Scope`) is a public `@Incubating` interface in `io.github.rey5137.topolith.spring.boot`; no bean means no tenant propagation and two beans fail with TL0034. An over-long tenant fails the call with a `TopolithException` carrying TL0038 instead of being dropped. On an internal or loopback module's route handler, Topolith calls `open` with the sent tenant, or null when none was sent so the provider sees no tenant, and with the request's principal (`HttpServletRequest.getUserPrincipal()`: the `Authentication` under Spring Security, null when anonymous); `open` must reject a tenant the principal may not act for by throwing, which answers 403 without calling the provider, and the caller receives R-EXT-04's unspecified exception. Topolith restores MDC and tenant when the request completes; other routes never read the headers (owner, 2026-11-27: clear on provider, host validates; amended by D-98: the check is always installed on a module route, and by D-99: control characters are refused) (R-EXT-12, AC-EXT-48 through AC-EXT-52, AC-EXT-58) | Applications keep the tenant in their own holder (often the one their persistence layer reads), so setting MDC alone would not make it current; an SPI of two methods adapts any holder. It uses JDK types only, but only the HTTP path needs it and business code must need no Topolith type (INV-1), so it lives with the clients rather than in `topolith-core`. Running a provider without its caller's tenant could read another tenant's data, so that case fails loudly (INV-4). Restoring after completion keeps pooled server threads clean, and limiting the headers to module routes keeps them from reaching the host's own endpoints. A loopback module's routes are on the host's public port (D-76), so an authenticated end user could otherwise pick another tenant with a header; making the check part of `open` means a route trusts the header only through the host's decision. The parameter is `java.security.Principal` so Spring Security stays optional (INV-7): Spring Security's servlet integration returns the `Authentication` as the request's principal, and a host without it still gets the container's principal. Opening null when no tenant was sent gives the provider the no-tenant state an internal provider sees (INV-6). `open` takes a `TenantContext.Request` (`tenant()`, `principal()`, `moduleId()`: the module whose route is called). It is a final class that only Topolith constructs, plus `Request.of(...)` for host tests, so a later field adds an accessor without breaking implementors. Internal calls never call `open`, so `moduleId` has no internal-mode counterpart (owner, 2026-11-27) | M6.1, 2026-11-27; owner |
| D-92 | **The outgoing-auth hook is a Spring `ClientHttpRequestInterceptor`, registered per module with `ModuleClients.authenticate(<id>, <interceptor>)`; one hook per module.** It returns a group configurer bean like `ModuleClients.configure` (D-52, D-83) and accepts an external or loopback module; the hook runs after a customizer's interceptors and replaces `auth.type`'s built-in hook. Two hooks for one module, or a hook and an explicit `auth.type`, fail with TL0036; a default `Authorization` header set by a customizer on a module with any hook, relay included, fails startup with TL0036 naming the module, and a request whose `Authorization`, set by an interceptor before the hook, the hook changes fails before it is sent with a `TopolithException` carrying TL0036 (R-EXT-13, AC-EXT-55, AC-EXT-56) | RFC 0001 §6 asks for a hook per HTTP service group; the group is the module, so the hook is keyed by module id. Both built-in hooks are interceptors already (Spring Security's `OAuth2ClientHttpRequestInterceptor` among them), so a new Topolith interface would only wrap Spring's type; keeping Spring Security types out of the signature lets a host without Spring Security add an API key. A customizer cannot replace the interceptor list (D-48), so the hook is its own entry point. Two credential sources for one call would pick a winner silently (INV-4) | M6.1, 2026-11-27 |
| D-93 | **Token relay is the default for every external and loopback module.** `topolith.modules.<id>.auth.type` is `relay` (default), `client-credentials` or `none`. Relay sends `Authorization: Bearer` with the token of an `AbstractOAuth2TokenAuthenticationToken` on the calling thread and sends nothing, without failing, for no `Authentication` or another kind; without Spring Security's resource-server classes no hook is installed. Invalid or misplaced `auth.*` keys fail with TL0003; the keys are restart-only (TL0010, as D-77) (R-EXT-13, AC-EXT-53, AC-EXT-54, AC-EXT-56, AC-EXT-57) | Relay is what makes an extracted module see the caller the internal provider saw, so parity is on by default as P-2 asks; opting in per module would make every first extraction lose authentication silently. A default is not a winner: like R-EXT-03's timeouts it applies only when nothing is configured, while two configured sources fail (D-92). With no token there is nothing to send in any mode, so sending nothing is not a fallback | M6.1, 2026-11-27 |
| D-94 | **Client credentials are in 0.1.0 as `auth.type=client-credentials` with `auth.registration-id`.** The hook is Spring Security's `OAuth2ClientHttpRequestInterceptor` over an `AuthorizedClientServiceOAuth2AuthorizedClientManager` (client-credentials provider only) that Topolith always builds from the single `ClientRegistrationRepository` and `OAuth2AuthorizedClientService` beans, never a host `OAuth2AuthorizedClientManager` bean, authorizing a fixed principal named `topolith:<registration id>`; missing OAuth2 client classes, a missing or unknown registration, or a missing or second repository or service fail with TL0037. A host wanting its own manager uses `ModuleClients.authenticate` (D-92). It relaxes authentication parity deliberately: the provider sees the client's principal in loopback and external mode. "The same `Authentication`" across modes means the same `getName()` and authority set, which parity tests compare (R-EXT-13, AC-EXT-54, AC-EXT-56, AC-TEST-22) | RFC 0001 §6 names client credentials beside relay, Spring Security does the token work, and the cost is two keys and one check. The authorized-client-service manager works outside a servlet request, which a contract call may be (a `@Scheduled` job, an async thread); a host's manager bean is in a servlet application usually a `DefaultOAuth2AuthorizedClientManager`, which Spring Security has published by default since 6.2 and which needs the current `HttpServletRequest`, so preferring it would fail those calls. Authorizing the calling user instead of a fixed principal would request and store one token per user for a grant whose token does not depend on the user, and grow the authorized-client service without bound (M6.1 review). A service principal differs from the user by design, so the relaxation is stated rather than hidden (RFC 0001 §2 principle 4). Object identity, type and credentials necessarily differ once a token is decoded in another process, so only name and authorities can be the same | M6.1, 2026-11-27 |
| D-95 | **A caller without a bearer token, and a loopback host that cannot authenticate one, are documented gaps, not startup failures.** Relay sends nothing for a session login or an anonymous caller, and a host without resource-server configuration does not authenticate a relayed token, so in loopback and external mode the provider gets what its security chain makes of a request without credentials, while in internal mode it sees the caller's `SecurityContext` (R-EXT-13, AC-EXT-53) | Topolith cannot see reliably how a host's `SecurityFilterChain` authenticates a request (a decoder may be configured inline rather than as a bean), so a startup check would be a heuristic with false warnings for hosts that use form login on purpose. The difference is exactly what an extracted module would meet, and loopback is the mode built to show it before extraction (D-75) | M6.1, 2026-11-27 |
| D-96 | **A client-credentials hook's token request uses the host's token client bean, or its module's current timeouts and nothing else of the module's settings.** A client-credentials hook's token request uses the host's single `OAuth2AccessTokenResponseClient<OAuth2ClientCredentialsGrantRequest>` bean when there is one, as Spring Security's own manager does; two fail with TL0037. Otherwise Topolith gives the hook's `ClientCredentialsOAuth2AuthorizedClientProvider` Spring Security's `RestClientClientCredentialsTokenResponseClient`, with the converters and error handler Spring Security's default configures, over a request factory with the connect and read timeouts that module `<id>`'s client currently uses (R-EXT-03, refreshed with it by R-EXT-08) and Boot's built-in `HttpClientSettings.defaults()` for everything else. The module's SSL bundle, redirect settings and `spring.http.clients.*` settings are never applied: the token endpoint is the registration's authorization server, not the module's provider. A token request that fails on I/O, or is answered 5xx or 429, raises `ModuleUnavailableException` with D-43's kind (D-97). A provider response whose OAuth2 error is `invalid_token`, or a token request ending in `invalid_grant`, removes the token from the `OAuth2AuthorizedClientService`; a 401 counts as `invalid_token` unless its `WWW-Authenticate` names another error. The failed call is not retried, and the next call obtains a new token (R-EXT-03, R-EXT-08, R-EXT-13, AC-EXT-56, AC-EXT-59, AC-EXT-60) | Spring Security's default token client has no read timeout, so an unresponsive token endpoint would hang every call of the module whatever its own timeouts say; the token request is part of the call, so the call's limits apply to it, and each hook has its own provider, so the limits are those of the module whose call needed the token. The module's SSL bundle (Boot's `spring.http.serviceclient.<id>.ssl.bundle`) holds the trust and any client certificate for the provider's host, so applying it would (a) replace JVM trust and fail the handshake with a public authorization server, (b) send the module's client certificate to a third party, (c) make the outcome depend on which module fetched a registration's shared token first (INV-4), and (d) differ between loopback, where the bundle usually does not exist, and external mode (INV-6); a new per-module `auth.ssl-bundle` key fails (c) too and duplicates Spring (P-5). The token client bean is Spring Security's documented override point (for `private_key_jwt`, a proxy or custom trust), so ignoring it would pick a winner silently (INV-4). Only the R-EXT-08 rebuild changes the timeouts, never a re-read of the environment, so the token request and the call never drift apart. Removal goes by registration and principal: under a race it costs at most one extra token request, and a declared exception answering 401 without a header (R-EXT-04) also evicts, costing one token request per such call in every mode; a gateway that strips `WWW-Authenticate` would otherwise never evict. Replaying a failed non-idempotent call is not safe, so there is no retry | M6.4, 2026-11-27; architect, owner |
| D-97 | **A failed client-credentials token request is unwrapped only from Spring Security's own exception, and only an outage becomes `ModuleUnavailableException`.** The contract translator looks through the cause chain (up to 8 causes) only when the exception it receives is an `OAuth2AuthorizationException` (found by class name up the superclass chain, so `ClientAuthorizationException` counts and no Spring Security class is imported). A `ResourceAccessException` in that chain, a 5xx response or a 429 raises `ModuleUnavailableException` with D-43's `timeout` or `connection failure` kind, a 5xx also under a circuit breaker's `NoFallbackAvailableException`. An OAuth2 4xx error such as `invalid_client` or `unauthorized_client`, and an empty token response, stay unspecified: the caller gets the Spring Security exception as thrown. A host's own wrapper exception, or any other runtime exception, that holds a `ResourceAccessException` propagates as thrown (D-51); the M6.3 walk that mapped it was wider than D-96 asked and is removed. A token-request factory is built only when Topolith's own token client is used, and the one an R-EXT-08 refresh replaces is closed when it is `AutoCloseable` or `DisposableBean` (R-EXT-04, R-EXT-13, AC-EXT-61) | A token endpoint that is down, overloaded or behind a proxy answering 5xx or 429 is an outage of the called module, so business code that catches `ModuleUnavailableException` for resilience (D-55) must see it without catching an OAuth2 type (INV-1); an OAuth2 4xx error is a configuration error that retrying cannot fix, so it is left to surface as itself. Limiting the walk to Spring Security's wrapper keeps R-EXT-04's rule that a host's wrapper propagates as thrown, and matching it by name keeps Spring Security out of the translator (INV-7). Each unused factory held a client, a pool or a selector thread, and a replaced one was never released | M6 gate, 2026-11-27; owner |
| D-98 | **A host that exposes a module route always checks the tenant header: with no `TenantContext` bean, a request carrying `Topolith-Tenant` answers 500 with TL0039 and the provider does not run.** The provider half is installed on every host with an exposed internal or loopback module, not only when a key is listed or a `TenantContext` bean exists. A request with no tenant header passes on such a host, and MDC headers stay ignorable when no key is listed. The caller receives R-EXT-04's unspecified exception. A host exposing no module and a `none` module get nothing (INV-2). The check costs one pass over the header names of a module route's request. It corrects R-EXT-12's "a provider never runs without the caller's tenant" and TL0038's row, which claimed it (R-EXT-12, AC-EXT-51, AC-EXT-52, TL0039) | A provider extracted without its `TenantContext` bean, or with a misnamed profile, would silently run with no tenant or the server thread's own, a cross-tenant read or write risk that no test of internal mode shows (INV-4: nothing is missing silently). Refusing only when a tenant was sent leaves hosts that never use tenants unchanged | M6 gate, 2026-11-27; owner |
| D-99 | **A decoded `Topolith-Mdc-*` value or tenant with an ISO control character answers 400 on the provider; the caller never sends one.** The caller drops an MDC value with a control character and logs TL0035, and fails a call whose tenant has one before sending, with TL0038 (so the provider cannot run for the wrong tenant). The provider's 400 extends AC-EXT-50. The provider's interceptor is registered at the highest precedence so a host's own interceptors see the sent values (R-EXT-12, AC-EXT-50, AC-EXT-51) | Any client that reaches a module route can send the headers (R-EXT-12 Trust), and a decoded newline in MDC forges log lines. The cost is a stated parity exception: an internal provider sees the raw value | M6 gate, 2026-11-27; owner |
| D-100 | **Idempotency is declared explicitly with `@Idempotent` on an abstract contract method or contract interface and recorded as `idempotent=<contract>#<method>` in `format-version=1` descriptors, verified at startup with TL0040; a caller can also opt into retrying RFC 9110 safe HTTP methods per module with `remote.retry.safe-methods-idempotent=true` (default `false`).** `@Idempotent` (`io.github.rey5137.topolith.contract.Idempotent`, `topolith-core`, `@Incubating`, `@Documented`, `RUNTIME` retention, targets `TYPE` and `METHOD`, no members) is the only way to record a contract method in the descriptor's `idempotent` set; HTTP exchange annotations (`@GetExchange`, `@PutExchange`, `@DeleteExchange`, `@HttpExchange`) never enter the descriptor. On a provided contract interface `C`, a public abstract (non-`default`, non-`static`, non-`private`) interface method (`Object` methods excluded) is idempotent when `C` carries `@Idempotent`, or when the method declaration `C` exposes (on `C` if `C` declares or overrides it, else on the superinterface from which `C` inherits it) or that declaration's enclosing interface carries `@Idempotent`; a `default` method runs locally on the proxy and is never an HTTP exchange. Overloaded abstract methods of one name on `C` must agree on whether they are idempotent. The processor writes the sorted `<contract binary FQN>#<method name>` entries to `idempotent` in both `apis/<id>.properties` and `modules/<id>.properties` (`ApiDescriptor.idempotent()`, `ModuleDescriptor.idempotent()`) and fails with TL0013 when `@Idempotent` is on a non-interface, a type outside `api-packages`, a `default`, `static` or `private` interface method, or disagreeing overloads, or when a module build's classpath API differs. An absent or empty `idempotent` key parses to an empty set under `format-version=1`, so existing descriptors remain valid; a duplicate or malformed entry or a contract not in `provides` fails with TL0013. At startup, for every `internal`, `loopback` or `external` module (`none` is not checked, INV-2), a mismatch between the descriptor's `idempotent` set and the loaded contracts' `@Idempotent` annotations, a mismatch between an internal or loopback module's module and API descriptors on `idempotent`, `@Idempotent` on a `default` method or disagreeing overloads on a contract, or `@Idempotent` on a separate `remote.http-interface` (D-49) fails with TL0040. On the caller, `topolith.modules.<id>.remote.retry.safe-methods-idempotent` (boolean, default `false`) optionally treats an unannotated exchange whose resolved HTTP method on the caller's exchange interface (the contract itself, or a D-49 separate `remote.http-interface`) is `GET`, `HEAD`, `OPTIONS` or `TRACE` (RFC 9110 §9.2.1) as idempotent for retry; `PUT`, `DELETE`, `POST` and `PATCH` are never retried without `@Idempotent`. Supersedes D-16 in part (R-DESC-02, R-DESC-03, R-DESC-05, R-EXT-14, AC-DESC-11 through AC-DESC-13, AC-EXT-62, AC-EXT-69) | Under D-49 a contract in `*-api` need not carry `@HttpExchange`, adopted legacy services often have side-effecting `GET`/`PUT`/`DELETE` routes or idempotent `POST` queries and commands, and the M7 exit requires that a non-idempotent call is never retried (INV-4); defaulting `safe-methods-idempotent` to `false` keeps retry explicit by default while letting a caller opt into RFC 9110 safe-method retry per module without touching `*-api` or risking `PUT`/`DELETE` side effects. Rejecting `@Idempotent` on a `default` method prevents retrying a local proxy method that calls a non-idempotent exchange. Living in `io.github.rey5137.topolith.contract` keeps INV-1 and D-54; `RUNTIME` retention lets both javac and startup reflection read the annotation. Keeping `idempotent` in `format-version=1` without bumping the format version (D-39) is safe only because `0.1.0` is unreleased, so no published `format-version=1` reader exists to reject the key | RFC 0001 §5; M7.1, 2026-11-27; owner; Q-8 |
| D-101 | **Per-group retry is off by default (`max-attempts=1`), wired in `topolith-spring-cloud` over Spring Framework 7's `org.springframework.core.retry`, and retries only idempotent calls on transient provider transport failures.** Configured per `external` or `loopback` module under `topolith.modules.<id>.remote.retry`: `max-attempts` (int in `[1, 10]`, default `1`), `initial-backoff` (duration `>= 0`, default `100ms`), `max-backoff` (duration `>= initial-backoff`, default `max(1s, initial-backoff)`), `multiplier` (double `>= 1.0`, finite, default `2.0`) and `safe-methods-idempotent` (boolean, default `false`), where wait before retry $k \ge 1$ is $\min(\text{max-backoff}, \text{initial-backoff} \times \text{multiplier}^{k-1})$. Retry applies per abstract contract method exchange when `max-attempts > 1` and the method is in `idempotent` or eligible through `safe-methods-idempotent=true` (D-100); a non-idempotent exchange makes at most one attempt. Retryable outcomes are an allowlist of four provider-hop transport failures (D-105): connection failures (`ResourceAccessException` other than timeout, including R-EXT-10 `connection-failure`), connect or read timeouts (`ResourceAccessException` timeout, including R-EXT-10 `timeout` or latency timeout), circuit-breaker time-limiter `TimeoutException` (under Spring Cloud's global http-services breaker), and HTTP 502, 503 or 504 responses without a Topolith `urn:topolith:problem:contract-exception` body (including R-EXT-10 `unavailable`). Every other outcome is not retried: any Topolith contract-exception problem (a declared exception, a provider's own `ModuleUnavailableException` problem, or an unrebuildable class), any 4xx (including 401 with `client-credentials`, D-96, and 429), a 5xx without a Topolith problem other than 502, 503 or 504 (such as 500), zero LoadBalancer instances (`no instance`), an open circuit (`CallNotPermittedException`), a client-credentials token-request failure (`OAuth2AuthorizationException`, D-97), a call-time `TopolithException` (`TL0036`, `TL0038`), or any other exception. Tuning keys (`initial-backoff`, `max-backoff`, `multiplier`, `safe-methods-idempotent`) are allowed when `max-attempts` is unset or `1` (validated, ignored while off). Setting `remote.retry.*` on an `internal`, `none` or unknown module, an unknown key, an invalid value (an explicit `max-backoff` below `initial-backoff` included), or `max-attempts > 1` alongside `spring.cloud.circuitbreaker.http-services.enabled=true` fails with TL0003; `max-attempts > 1` without `topolith-spring-cloud`'s resilience configuration (which is not gated on `EnvironmentChangeEvent` or `spring-cloud-context`) fails with TL0041. Amended by D-105; supersedes D-16 in part (R-EXT-14, AC-EXT-62 through AC-EXT-64, AC-EXT-67, AC-EXT-69) | Defaulting retry off avoids surprising replay latency unless a host asks for it (INV-4), allowing validated tuning keys while `max-attempts=1` lets an operator disable retry with a single key during an incident, and defaulting `max-backoff` to `max(1s, initial-backoff)` avoids failing an unset key when `initial-backoff` exceeds `1s`. Spring Framework 7's `org.springframework.core.retry` is already in `spring-core`, while wiring it in `topolith-spring-cloud` (independent of `spring-cloud-context`) matches RFC 0001 §5 and M7.3 without a silent skip when `spring-cloud-context` is absent. A provider's Topolith problem naming `ModuleUnavailableException` means the provider already ran and threw from its own downstream call, which may not have been idempotent, so it is never retried; an open circuit or empty LoadBalancer cache cannot be healed by immediate local retry | RFC 0001 §5; M7.1, 2026-11-27; owner; Q-6 |
| D-102 | **Per-group circuit breaker is off by default (`enabled=false`), wired in `topolith-spring-cloud` over Spring Cloud CircuitBreaker inside retry and without fallback; declared exceptions and provider `ModuleUnavailableException` problems do not trip the breaker and survive it.** Configured per `external` or `loopback` module under `topolith.modules.<id>.remote.circuit-breaker`: `enabled` (boolean, default `false`), `failure-rate-threshold` (float in `(0, 100]`, default `50`), `sliding-window-size` (int `>= 1`, default `100`), `minimum-number-of-calls` (int in `[1, sliding-window-size]`, default `min(10, sliding-window-size)`; an explicit value above the window fails TL0003) and `wait-duration-in-open-state` (duration of at least `1ms`, default `60s`). Each attempt runs on the calling thread with no time limiter and no bulkhead, governed by R-EXT-03's connect and read timeouts. Only provider-hop transport and availability failures record as breaker failures (D-105), whereas every Topolith problem response (a declared exception, a provider's own `ModuleUnavailableException`, or an unrebuildable class), any 4xx, a failed token request, `TopolithException` (`TL0036`, `TL0038`) and any other exception are ignored, and declared exceptions unwrap from `NoFallbackAvailableException` through `ContractCallTranslator` as their declared type (D-51); an open-circuit rejection (`CallNotPermittedException` with Resilience4j) becomes `ModuleUnavailableException` with kind `circuit open`. Retry runs outside the circuit breaker so each attempt enters the breaker and an open circuit stops retry immediately. Threshold keys are allowed when `enabled` is unset or `false` (validated, ignored while off). Topolith installs no fallback, and a host `@HttpServiceFallback` targeting a module group, `minimum-number-of-calls` above the effective `sliding-window-size`, `enabled=true` alongside `spring.cloud.circuitbreaker.http-services.enabled=true` or another source configuring breaker `<id>` (D-105), or an invalid or misplaced `remote.circuit-breaker.*` key fails with TL0003; `enabled=true` without `topolith-spring-cloud` and exactly one supported `CircuitBreakerFactory` bean fails with TL0041. Amends D-51; amended by D-105; supersedes D-16 in part (R-EXT-04, R-EXT-15, AC-EXT-65, AC-EXT-67) | A declared exception or a provider's downstream `ModuleUnavailableException` problem is an HTTP response from a running provider and never opens a circuit for the whole provider module in internal mode, so ignoring it in the breaker preserves parity (INV-6) while D-51's unwrapping preserves its exception type (M7 exit). Running retry outside the breaker lets each failed attempt count toward the window and stops retries as soon as the circuit opens, and running on the calling thread with no time limiter or bulkhead keeps R-EXT-03's 5s default read timeout and R-EXT-11's parent observation scope intact. Rejecting `minimum-number-of-calls > sliding-window-size` avoids Resilience4j's silent cap (INV-4) | RFC 0001 §5; M7.1, 2026-11-27; owner; Q-6 |
| D-103 | **Retry and circuit breaker preserve mode parity, the single `topolith.module.call` observation, loopback fault order, context headers and outgoing auth.** An `internal` module has no transport and installs neither retry nor a circuit breaker; a `loopback` module's group client gets the same per-group retry and circuit breaker as an `external` module's; a `none` module registers no retry or circuit-breaker bean, configurer or decorator (INV-2). In `loopback` mode, each retry attempt draws the next entry from the module's R-EXT-10 seeded fault sequence (for a `timeout` fault on an idempotent call, the provider ran on the timed-out attempt and runs again on the retry). `ModuleCallObserver` (R-EXT-11) sits outside `ContractCallTranslator` and retry, so one contract call records exactly one `topolith.module.call` observation whose `exception` tag reflects the call's final outcome (`none` when a retry succeeds), while each HTTP attempt records its own `http.client.requests` child observation under it. Listed MDC headers, `Topolith-Tenant` (R-EXT-12) and the relayed bearer token (`auth.type=relay`, R-EXT-13) captured on the calling thread are sent on every attempt (R-EXT-14, R-EXT-15, R-TEST-05, AC-EXT-63, AC-EXT-66, AC-TEST-24) | A retry is an implementation detail of one contract call's transport, so recording one `topolith.module.call` observation per contract call matches internal mode's call count (INV-6) while the child `http.client.requests` observations still show every HTTP attempt in traces and metrics. Drawing from the R-EXT-10 fault sequence per attempt lets loopback tests verify that idempotent methods recover from transient faults and tolerate duplicate execution on a read timeout while non-idempotent methods never replay. Capturing context and relay attributes on `HttpRequestValues` before the exchange adapter runs keeps every retry attempt authenticated and tenant-scoped | RFC 0001 §5, §6; M7.1, 2026-11-27 |
| D-104 | **An `external` module's `remote.retry.*` and `remote.circuit-breaker.*` settings are rebuilt independently on refresh; a `loopback` module's are restart-only.** With `topolith-spring-cloud`, an `EnvironmentChangeEvent` on an `external` module rebuilds only the changed part of the module's client: changing `remote.retry.*` validates and swaps only the group's retry policy (leaving the running circuit breaker and its open/half-open/closed state untouched); changing `remote.circuit-breaker.*` validates and rebuilds only the group's circuit breaker (resetting the rebuilt breaker to closed with an empty window under the new thresholds, or removing it when `enabled` becomes `false`), while changing only URL, service id or timeouts leaves both the retry policy and the circuit breaker untouched; calls already in flight finish on the previous policy and breaker (D-12, D-50). Tuning and threshold keys remain allowed when retry or the breaker is turned off on refresh (Owner decision 4). If the refreshed settings are invalid (any TL0003 or TL0041 condition) or the rebuild fails, Topolith keeps the running retry policy and circuit breaker unchanged, logs warning TL0011 and reports the failure on the `topolith` actuator endpoint (D-14). On a `loopback` module, `remote.retry.*` and `remote.circuit-breaker.*` are restart-only like its other client settings (D-77): a refresh changing one leaves the client unchanged, logs warning TL0010 naming the module and the key, and marks restart pending until every such key again matches its running value (D-13). Answers Q-23; amends D-12 and D-51; supersedes D-16 in part (R-EXT-08, R-EXT-14, R-EXT-15, AC-EXT-68) | Retry and circuit-breaker thresholds are operational tuning like timeouts, not topology (INV-9), and D-12 originally included them in external client refresh; swapping the retry policy and the circuit breaker independently prevents a retry or timeout tweak during an outage from resetting an open circuit breaker to closed and flooding a failing provider, while allowing tuning keys while off lets an operator flip `enabled=false` or `max-attempts=1` alone. Loopback targets the host's own server with fixed per-context test inputs, so keeping its resilience keys restart-only matches D-77 | M7.1, 2026-11-27; owner; Q-23 |
| D-105 | **Retry, breaker and translation share one allowlist outcome classification; only provider-hop transport and availability failures trip the breaker; Topolith owns breaker `<id>` on exactly one supported `CircuitBreakerFactory` (0.1: Resilience4j).** The circuit breaker records a failure only for a provider-hop transport or availability failure — (1) connection failure, (2) connect, read or time-limiter timeout, (3) any 5xx response without a Topolith `urn:topolith:problem:contract-exception` body (502, 503, 504 and any other 5xx such as 500 without a Topolith problem), or (4) zero LoadBalancer instances — and records a success on a normal response; every other outcome is explicitly ignored (neither failure nor success), including any Topolith problem response (a declared exception, a provider's own `ModuleUnavailableException` problem with a downstream `moduleId()`, or an unrebuildable class), any 4xx response (401 `invalid_token` eviction and 429 included), a failed client-credentials token request (`OAuth2AuthorizationException`, D-97), a `TopolithException` (`TL0036`, `TL0038`) and any other exception. Retry uses the subset of rows (1)–(3) and 502/503/504 without a Topolith problem after unwrapping one `NoFallbackAvailableException` (by class name, as in D-51), stopping immediately on an open-circuit rejection (`CallNotPermittedException`). The five `remote.circuit-breaker.*` keys are implementation-neutral, and unexposed settings stay at the implementation's documented defaults from a fresh builder; in 0.1 the only supported factory is `Resilience4JCircuitBreakerFactory`, wired through a package-private adapter in `topolith-spring-cloud` (no public SPI; another implementation is added later as an adapter with no key or rule change, Q-31). `remote.circuit-breaker.enabled=true` requires `topolith-spring-cloud`'s resilience configuration and exactly one supported `CircuitBreakerFactory` bean; zero, two or more, or an unsupported implementation fails with TL0041 naming the module and beans found. Another source configuring breaker `<id>` (a Spring Cloud `Customizer`/`configure` for `<id>`, `resilience4j.circuitbreaker` or `resilience4j.timelimiter` `instances.<id>`/`configs.<id>`, or `spring.cloud.circuitbreaker.resilience4j.disable-time-limiter-map.<id>`), a breaker named `<id>` already in `CircuitBreakerRegistry`, an active Resilience4j bulkhead provider on the factory (`spring.cloud.circuitbreaker.bulkhead.resilience4j.enabled=false` fix-it), or `spring.cloud.circuitbreaker.http-services.enabled=true` (when `enabled=true` or `max-attempts > 1`) fails with TL0003. Each attempt runs on the calling thread with no time limiter and no bulkhead. Amends D-51, D-101 and D-102 (R-EXT-04, R-EXT-14, R-EXT-15, AC-EXT-64, AC-EXT-65, AC-EXT-67) | Recording a provider's downstream `ModuleUnavailableException` problem opens the caller's circuit for the entire provider module and changes the caller-visible `moduleId()` from the downstream module to the provider for a fault internal mode localizes (INV-6). Resilience4j records every non-ignored exception by default, and host customizers, pre-existing registry entries and Spring Cloud's default-on Resilience4j bulkhead each silently alter thresholds, exception types, concurrency or the calling thread (breaking R-EXT-11's parent observation scope) if not rejected (INV-4, INV-6). Unwrapping one `NoFallbackAvailableException` in the shared classifier lets retry classify attempt failures when the breaker wraps the exchange inside retry. Neutral keys and a package-private adapter keep a second implementation additive without freezing a public SPI in 0.1 | M7.1 fix round 1, 2026-11-27; architect, owner |
| D-106 | **While any module has retry (`max-attempts > 1`) or its circuit breaker enabled, Topolith defaults Spring Cloud's global `spring.cloud.circuitbreaker.http-services.enabled` to `false`; an explicit `true` stays TL0003.** The default is a lowest-priority property, so a host's own value wins. Without a module asking for retry or a breaker the key is left alone. Spring Cloud applies its global breaker only at startup: the key is read by a condition, and nothing reads a refreshed value. So validation uses the running state, whether Spring Cloud's HTTP-service breaker configurer (`CircuitBreakerRestClientHttpServiceGroupConfigurer`) is in the context, and not the key's current value. At startup, that configurer together with a module whose retry or breaker is on fails with TL0003, even without an explicit `=true`. On refresh, turning an `external` module's retry or breaker on while the configurer is in the context does not take effect: retry and the breaker stay off, Topolith logs TL0010 naming the module and the key, and marks restart pending until both are off again (D-13); on the next start the default above applies (R-EXT-08, R-EXT-14, R-EXT-15, AC-EXT-67, AC-EXT-68) | Spring Cloud enables that global breaker when the key is unset and a `CircuitBreakerFactory` bean exists, and it would wrap every group, Topolith's included, on another thread with a time limiter, breaking R-EXT-15's calling-thread rule and R-EXT-11's observation scope. Failing on an unset key would force every adopter to set it; an explicit `true` is a stated conflict | M7.3, 2026-11-27; owner. Amended M7.4, 2026-11-27, architect ruling |
| D-107 | **A contract call captures its retry policy and circuit-breaker instance once, when it starts, and uses them for every attempt.** A refresh affects only calls started after the swap. The breaker is bound by instance, not by a registry-name lookup per attempt, so an attempt in flight never records into a rebuilt breaker or re-creates a removed one. Clarifies D-104 (R-EXT-14, R-EXT-15, AC-EXT-65, AC-EXT-68) | D-104 and AC-EXT-68 say calls in flight finish on the previous policy and breaker; AC-EXT-65 counts one failure or success per call and stops a retry when the circuit opens, and D-104's rebuilt breaker has an empty window only if old calls cannot record into it | M7.4, 2026-11-27; architect ruling |
| D-108 | **Removing or narrowing `@Idempotent` is a breaking contract change; adding it is compatible.** A caller decides retry eligibility from its own API descriptor's `idempotent` set (D-100, D-101), so removing `@Idempotent` from a contract method or interface, or adding a non-idempotent overload, requires an `api-version` major bump (R-VAL-04 then warns TL0023 on skew). A caller on an older API jar would otherwise retry a now non-idempotent call, and the cross-version check is the only signal Topolith has (INV-6). Amends D-100, R-DESC-05. | M7 gate, 2026-11-27; architect ruling, owner accepted |
| D-109 | **`io.github.rey5137.topolith.spring.boot.internal` is the internal seam between Topolith's Spring artifacts.** It holds the types topolith-spring-test, topolith-spring-cloud and topolith-spring-cloud-gateway share with topolith-spring-boot (fault sequences, D-78; resilience settings, modules, refresh hook and outcome classification, D-101 through D-107). It may depend only on the JDK, topolith-core, Spring Framework and Boot, never on Spring Cloud classes except by name (INV-7). It is not public API despite the `@Incubating` that AC-BUILD-15 requires; an ArchUnit rule (AC-BUILD-17) confines its dependents to those four artifacts (D-147). Q-31 decides whether any of it becomes a public SPI. Amends D-78. Amended by D-188: AOT-generated host code may also reference its `Recorded*` records. | M7 gate, 2026-11-27; architect ruling, owner accepted |
| D-110 | **A consumer-implemented SPI interface is marked `@ConsumerImplemented`; a contract provided only by a `@Bean` method is listed in the module declaration's `provides`.** `io.github.rey5137.topolith.contract.ConsumerImplemented` (`@Incubating`, RUNTIME, TYPE) on an interface in an api package leaves it out of the API's and the module's `provides`, and a class implementing it is not its provider; both sides drop marked interfaces before keeping the most-derived, so an unmarked supertype stays a contract unless marked too. `@TopolithModule.provides` (`String[]`, default empty) on a module declaration adds contracts that no concrete class under the package implements; each entry must be in the API's inferred `provides` and have no implementing class, and the attribute on an API declaration is a compile error. At startup an internal module needs exactly one bean for each listed contract among the definitions it contributes (several: TL0005; none: TL0044). A listed contract's bean is owned by its definition, so R-EXT-07's boundary and R-EXT-11's observation apply whatever its class. Before M8.6 a listed bean had no route and failed with TL0044 when loopback or exposed. M8.6 registers routes for listed beans (D-125), relaxing that failure compatibly (D-27). The descriptor format is unchanged. Amends D-29 (R-DESC-02, R-DESC-03, AC-DESC-14 through AC-DESC-16) | The marker states the SPI on the type, so the API and every module read one fact without a list that can drift; only a provider the processor cannot see needs a list. INV-1 holds because the marker is in the `contract` package | M8.1, 2026-11-27; owner; Q-11 (RFC 0002) |
| D-111 | **Excluding a Topolith auto-configuration that activates modules, while a module is `internal` or `loopback`, fails startup with TL0042.** An `AutoConfigurationImportListener` registered in `META-INF/spring.factories` reads the exclusions of each `@EnableAutoConfiguration` import; any auto-configuration that activates modules among them (`TopolithAutoConfiguration` and the `Jpa`, `JpaRepositories`, `JdbcRepositories`, `R2dbcRepositories`, `MongoRepositories`, `MyBatisRepositories`, `Flyway` and `Liquibase` `*ModulesAutoConfiguration` classes of `topolith-spring-boot` (nine, as imported; a test keeps the list equal to `topolith-spring-boot`'s `AutoConfiguration.imports`; the R2DBC, MongoDB and MyBatis entries came with M8.4 and were listed at the M8 gate)), with an internal or loopback module in the resolved topology, fails naming the excluded class; excluding one that activates no module, such as `topolith-spring-cloud`'s resilience configuration, is not checked (TL0041 covers it). The check resolves the topology for itself and registers nothing. A test slice that does not include Topolith's auto-configuration is not an exclusion and is not checked. Answers the rest of D-61 (R-MODE-02, AC-MODE-55) | Only an explicit exclusion is checked, so a slice test never misfires; the import filter keeps running without the auto-configuration, so the failure was silent | M8.1, 2026-11-27; owner; Q-13 (RFC 0002) |
| D-112 | **Topolith runs a Pattern A module's migrations on the module's own DataSource when the module declares no runner.** A module with scripts under `db/modules/<id>`, exactly one DataSource bean of its own and no Flyway, `FlywayMigrationInitializer` or `SpringLiquibase` of its own gets Topolith's module runner on that DataSource, with the same tracking tables, order and limits as on the host's. A runner of its own still owns its migrations (P-2); several module DataSources and no runner fail with TL0020. Amends D-32's Pattern A (R-MODE-04, AC-MODE-56, AC-MODE-57); amended by D-134 | Removes the one piece of boilerplate Pattern A still needed; Topolith acts only when the DataSource is unambiguous (INV-4) | M8.1, 2026-11-27; owner; Q-16 (RFC 0002) |
| D-113 | **Topolith registers each internal module's Spring Data R2DBC and MongoDB repositories and MyBatis mappers, as it does JPA and JDBC.** One auto-configuration per store, each `@ConditionalOnClass` on its store, scans only internal and loopback module packages, backs off for a module's own registration and restores the host's scan as the JDBC registrar does. MyBatis mappers bind to the host's single `SqlSessionFactory`; several, none of them the module's, fail with TL0024. Amends D-36 (R-MODE-04, AC-MODE-58 through AC-MODE-60) | Leaving any store behind keeps TL0024 as a trap for its adopters; registration is tested at the bean-definition level, so no database server is needed | M8.1, 2026-11-27; owner; Q-17 (RFC 0002) |
| D-114 | **A host's `mybatis.mapper-locations` that reaches a module's resource fails startup with TL0043, in every mode.** The locations are resolved at startup; a resource owned by a module (D-61's resource ownership) fails naming the location and the resource. A module's mapper XML lives beside its mapper interface, where MyBatis loads it. The standalone module (`topolith.standalone`) is exempt, as in TL0018: there the module is the application (R-MODE-04, AC-MODE-61); amended by D-135 | TL0020's host-location rule applied to MyBatis: a `none` module's XML would otherwise load (INV-2), and a host that starts in one topology starts in all of them | M8.1, 2026-11-27; owner; Q-18 (RFC 0002) |
| D-115 | **A module declaration may have no api packages.** `@TopolithModule.api()` defaults to empty. A module declaration without api packages writes a module descriptor without `api-packages`, `provides` or `idempotent`, and no API descriptor; `api-version` stays required. An API declaration still needs at least one package. `external` or `loopback` for such a module fails with TL0003 (nothing to call); `internal` and `none` apply as usual. Amends D-27 and D-29 (R-DESC-01, R-DESC-04, R-MODE-01, AC-DESC-17, AC-DESC-18, AC-MODE-62) | A listener-only or job module no longer needs an API artifact holding a placeholder type; relaxing the descriptor stays compatible (D-27) | M8.1, 2026-11-27; owner; Q-19 (RFC 0002) |
| D-116 | **A contract method may declare checked exceptions in its `throws` clause; they cross as declared exceptions.** A checked exception class named in a contract method's `throws` clause must itself lie in an api package and meet the same public-class, constructor and `@ResponseStatus` rules as an unchecked one; a thrown subclass outside the api packages is rebuilt as its nearest api-package ancestor, which the method declares, and thrown by the caller. TL0027 no longer rejects a declared checked exception, only a named class outside the api packages (even one extending an api-package exception) or one that cannot be rebuilt. An exception's fields beyond its message and its cause chain still do not cross; a payload (RFC 0002 Q-21 option C) stays open for a later release. Amends D-43 (R-EXT-04, AC-EXT-70, AC-EXT-71) | Checked exceptions are common in contracts written before extraction; the payload's mapper rules are the least settled part and can be added compatibly | M8.1, 2026-11-27; owner; Q-21 (RFC 0002) |
| D-117 | **A 401, 403, 404, 405 or 415 that the module's handler did not produce becomes `ModuleUnavailableException`; `IllegalArgumentException`, `IllegalStateException` and `UnsupportedOperationException` are declared.** Topolith sets the response header `Topolith-Module: <id>` before a non-audience module route's handler runs (R-AUD-01; after the tenant check), so a status without a Topolith problem and without the header (a missing route, a method or media type the route does not take, the host's security chain, a tenant rejection) is a topology failure, while the same status with the header came from provider code (`ResponseStatusException`, method security) and stays undeclared, as in internal mode. The new kinds are `status 401`, `status 403`, `status 404`, `status 405` and `status 415`; their outcome is D-105's ignored one (no retry, no breaker failure). A `TenantContext` rejection (403) therefore reaches the caller as `ModuleUnavailableException`. The three JDK classes, and their subclasses as their nearest listed class, are declared in every module and cross with their message. Amends D-43, D-98 (R-EXT-04, R-EXT-12, AC-EXT-72 through AC-EXT-74) | These statuses are failures only the topology adds, so they get the type every caller already handles; the JDK exceptions crossed in internal mode and not in external mode (INV-6), and their message is what an internal caller already sees | M8.1, 2026-11-27; owner; Q-22 (RFC 0002) |
| D-118 | **`TopolithTestSupport.awaitVersionChecks(ApplicationContext, Duration)` waits for the remote version check; a closed context stops it.** The helper (public, `@Incubating`, `topolith-spring-test`) reaches the check through the D-109 seam and returns whether it finished in time. Context close interrupts the check thread and drops any TL0015 or TL0023 line after close (R-VAL-04, R-TEST-06, AC-VAL-15, AC-TEST-25) | The wait is a testing concern, so it stays out of the production API; the close guard fixes the race for every host | M8.1, 2026-11-27; owner; Q-24 (RFC 0002) |
| D-119 | **The by-value proxy is on by default in Spring TestContext contexts; `topolith.test.parity=warn` is P-2's release valve.** With `topolith-spring-test` present, every internal module's contracts are wrapped. `topolith.test.parity` is `fail` (default) or `warn`, read from the test context's `Environment`; there is no `off`. A `warn` run returns the provider's own result or exception and logs each violation once as TL0045, naming the module, method and JSON path, never the value. `@TopolithByValue` narrows the module ids; an `ApplicationContextRunner` context keeps `byValue()` opt-in. A missing JSON HTTP message converter fails context load only when an internal module provides a contract the proxy would wrap. Supersedes D-79's opt-in (R-TEST-04, AC-TEST-26 through AC-TEST-28) | 0.1.0 has no users to ratchet, starting strict stays compatible (D-27), and `warn` is exactly the valve P-2 promises | M8.1, 2026-11-27; owner; Q-26 (RFC 0002) |
| D-120 | **A loopback module's cross-module events go through the externalization adapter, as an external module's do; without an adapter startup fails with the external case's code.** Decision only: mode-aware events land in 0.3 (RFC 0001 §7), which builds this (R-MODE-06). Built in 0.1.0 by D-177 and D-184 | Loopback exercises the remote path in one process for every crossing; in-process delivery would hide the serialization and ordering gaps loopback exists to show | M8.1, 2026-11-27; owner; Q-27 (RFC 0002) |
| D-121 | **Relay also sends a login session's access token; a module route warns once when a relayed bearer token was not authenticated.** With `spring-security-oauth2-client` present, for an `OAuth2AuthenticationToken` relay resolves the session's `OAuth2AuthorizedClient` through a manager Topolith builds from the host's `ClientRegistrationRepository` and `OAuth2AuthorizedClientRepository` (never a host manager bean, so no winner is picked), refreshing as Spring does, and sends its access token; nothing resolved, or no current servlet request, sends nothing. As for `client-credentials` it needs exactly one of each repository bean: none turns session relay off, several fail startup with TL0047 when a module relays. A request to a module route that carries `Authorization: Bearer` and reaches the handler unauthenticated or anonymous logs TL0046 once per module. Amends D-93 and D-95 (R-EXT-13, AC-EXT-75, AC-EXT-76) | Session-based UIs are the common caller; the warning reports what happened, never a guess about the security chain, which answers D-95's objection to a startup heuristic | M8.1, 2026-11-27; owner; Q-28 (RFC 0002) |
| D-122 | **A host `ContextCarrier` bean carries one more string value across a call.** `ContextCarrier` (public, `@Incubating`, `io.github.rey5137.topolith.spring.boot`, host beans only, as `TenantContext`): `String name()`, `String current()`, `Scope open(String value)`. Each value crosses as `Topolith-Context-<name>` under D-90's encoding and limits; an invalid or duplicate name, or more than 16 MDC keys and carriers together, fails with TL0034, and an oversize or control-character value logs TL0035 naming the carrier. W3C baggage with a tracer stays Micrometer Tracing's (`management.tracing.baggage.remote-fields`), which the docs show. Amends D-90 (R-EXT-12, AC-EXT-77, AC-EXT-78) | String-typed by construction and the same shape as `TenantContext`; `ThreadLocalAccessor` values have no string form, and baggage without a tracer would duplicate Micrometer Tracing | M8.1, 2026-11-27; owner; Q-29 (RFC 0002) |
| D-123 | **Topolith's `exception` key is the parity contract of a call's error; Micrometer's `error` tag is not.** `error` names the class the caller receives in its mode, so it differs for a declared exception's subclass outside the api packages and for an undeclared exception; Topolith neither replaces the host's meter handler (INV-4) nor records a substitute error (R-EXT-11, AC-EXT-79) | Only `exception` can match in every case | M8.1, 2026-11-27; owner; Q-30 (RFC 0002) |
| D-124 | **The circuit-breaker adapter stays internal; a second supported implementation adds a package-private adapter and a bean-name selection key.** When it ships, a host with several supported `CircuitBreakerFactory` beans selects one with `topolith.resilience.circuit-breaker.factory=<bean name>`; without the key it still fails with TL0041. No public SPI until two implementations show what it needs. Decision only (R-EXT-15) | An SPI now would have to expose ownership checks and D-105's outcome recording, which are still moving | M8.1, 2026-11-27; owner; Q-31 (RFC 0002) |
| D-125 | **Topolith registers routes for a listed contract's bean (from M8.6).** For a module that is internal and exposed, or loopback, each abstract method of a contract listed in its declaration's `provides` gets one route invoking the module's bean of that contract, selected by bean-definition ownership, never by type. The mapping comes from Spring's own `getMappingForMethod` on a private, non-bean `RequestMappingHandlerMapping` subclass copying the host mapping's configuration and the `/<id>` prefix, registered with `registerMapping` from a `SmartInitializingSingleton`; no functional route. A method without an `@HttpExchange`-family annotation is TL0026; a path clash is TL0005 (amended by D-136: TL0048). A handler-to-module registry, consulted first wherever Topolith decides a handler's module, gives the route the prefix, tenant check, `Topolith-Module` header, problem translation and exactly one observation per call; a `BeanPostProcessor` on `RequestMappingHandlerAdapter` puts a delegating return-value handler first for those methods only, writing the body as `@ResponseBody` would; AOT hints cover the contract methods and binding types. Relaxes D-110's TL0044 for listed contracts on loopback or exposed modules (R-EXT-05, R-DESC-02, AC-EXT-80, AC-EXT-81) | Ownership by class package would make such a route a host route (no tenant check, no problem translation, no header: INV-6), a lambda or proxy carries no `@ResponseBody`, `registerMapping` skips the prefix and unexposure, and a proxy's bean type would double the observation; the design closes each on standard extension points (INV-8). `WebMvcRegistrations` would silently drop a host's own (INV-4) and a runtime CGLIB introduction breaks native images (INV-9) | M8.1, 2026-11-27; owner, architect design; Q-32 (RFC 0002) |
| D-126 | **Every method of every contract an exposed or loopback module provides must have a module route; TL0044 otherwise.** At startup, for each module that is internal and exposed, or loopback, each abstract method of each provided contract must be implemented by a handler method of a bean the module owns by definition, or (from M8.6) by a route D-125 registers. An inferred contract implemented only by a non-handler `@Service` fails with TL0044 naming the module, contract, method and the module `@RestController` fix (R-EXT-05, AC-EXT-82) | Without the check the caller finds the missing route only at call time, as D-117's `status 404`; INV-4 wants the provider to fail at startup | M8.1, 2026-11-27; owner, architect review; Q-33 (RFC 0002) |
| D-127 | **The module term stays `api`; prose says "module API" wherever a gateway-facing surface is discussed.** `@TopolithModule.api()`, `api-packages`, `api-version`, the API descriptor and the API artifact keep their names: the API is the whole surface a module publishes (contract interfaces, value types, exceptions), and a contract is one provider interface in it. The gateway-facing routes proposed in Q-34 get a name without "API" in it | Renaming to `contracts` would make one word name both the whole and its parts, collides with Spring Cloud Contract's meaning, and would churn the descriptor format; `order-api` is the familiar artifact idiom. "Public API" already means the library's Java surface (D-109) | M8, 2026-11-27; owner |
| D-128 | **Startup reads a module declaration's listed `provides` from its `package-info.class`.** The descriptor does not tell listed contracts from inferred ones (D-110 keeps its format), so for each internal or loopback module Topolith parses, without loading, every `<package>/package-info.class` on the class path and takes the `provides` of the `@TopolithModule` (class retention) whose `id` is the module's, kept only where the descriptor's `provides` has them. A `none` or `external` module's declaration is never read (INV-2). Those contracts drive D-110's startup checks and let the R-EXT-07 boundary and the R-EXT-11 observation advise the listed contract's bean by its definition's owner when its class lies outside the module's package (R-DESC-02, AC-DESC-15, AC-DESC-16) Amended (0.2 carry-forward): `package-info.class` is read as a class-path resource, which a native image does not have (D-5), so `listed()` would be empty there and the listed-contract checks and ownership would silently stop applying; the AOT item registers `<package>/package-info.class` resource hints or writes the listed set into the generated code (INV-9). | A descriptor key would change the format D-110 keeps; the class file is in the module's own artifact beside the descriptor, and Spring's annotation metadata skips class-retention annotations, so ASM reads it as the boundary check already reads module classes | M8.3, 2026-11-27; builder |
| D-129 | **A controller route covers a contract method when its handler is the module's by definition and by class; registered listed routes also count.** D-126's coverage counts a controller handler method whose bean definition the module owns (D-61) and whose class lies in the module's package, or a listed-contract route in the M8.6 handler registry (D-125); a module `@Bean` returning a controller class from outside its package is therefore uncovered, TL0044. The check runs once every singleton exists, before the server starts, over the handler methods of every `RequestMappingHandlerMapping`, and matches the handler method that implements the contract method in the handler's class (R-EXT-05, AC-EXT-82) | Counting the definition alone would pass a route served at the host's path, which the caller still finds only as a `status 404`, the failure D-126 exists to move to startup | M8.3, 2026-11-27; builder |
| D-130 | **The runner D-112 adds on a module's own DataSource takes none of the host's tool settings.** It gets the module's location or master file and its own tracking tables (Flyway baselined at version 0 as on the host's), the same ordering and the same limits, but no schemas, placeholders, contexts or connection settings from the host's Flyway, Liquibase or `spring.flyway.*`/`spring.liquibase.*`, which describe the host's database. A module that needs settings declares its own runner (P-2). A runner of the module's own, on its DataSource or the host's, means Topolith adds none, and one of the other tool than its files keeps TL0020 (R-MODE-04, AC-MODE-56, AC-MODE-57) | Copying the host's schema or placeholders onto another database would migrate the wrong schema silently (INV-4) | M8.3, 2026-11-27; builder |
| D-131 | **A session-relay refresh that fails sends nothing; the call proceeds unauthenticated**, as D-121's nothing-resolved case (R-EXT-13, AC-EXT-75) | A failed refresh resolves no access token | M8.8, 2026-11-28; orchestrator, owner may revisit |
| D-132 | **Environment and integration coverage deferred from M8.9.**<br>Real WAR packaging: the sample host packages a JAR, not a WAR.<br>Real Gradle build: CI builds with Maven; processor-generated descriptors beside classes and a separate resource baseline are tested.<br>Hand-written Gradle descriptors in `src/main/resources`: `resources/main` becomes the descriptor root, so startup scans no module classes; ArchUnit still checks the build.<br>Real DevTools `RestartClassLoader`: a restart-style child loader is tested instead.<br>JVM `process-aot`: AOT and native support are scheduled for 0.2 (D-5).<br>AspectJ load-time weaving: requires an agent-enabled integration fixture.<br>Real MyBatis TL0024: requires a real mapper registration fixture and dependency wiring.<br>`Page`/`Entity` test stubs: rename or replace if Spring Data or JPA joins the test module's classpath.<br>TL0041 unreadable-member startup and refresh: require an incompatible resilience library fixture; adapter reflection is tested separately.<br>Refresh without Spring Cloud Commons: requires an isolated classpath without the refresh event type.<br>Bulkhead TL0003: `resilience4j-bulkhead` is not a build dependency; adding it only for one test is deferred.<br>Dashed and dashless module IDs sharing relaxed-bound settings: requires two distinct contract fixtures and competing module configuration.<br>Host `RestClientHttpServiceGroupConfigurer` lowest-precedence tie: requires a registration-order and outbound-call fixture beyond the existing ordered customizer test.<br>JUnit `@Nested` TL0032: requires a Spring TestContext integration fixture; a nested class is tested directly. | Tested: packaged and extracted JAR (AC-MODE-63/64), nested roots (AC-ARCH-36), Gradle-style roots (AC-ARCH-37), restart-style loader (AC-MODE-65), by-name lookup (AC-MODE-66), rebuilt breaker tags (AC-EXT-83). Excluded resilience refresh and token endpoint 5xx were already covered by AC-EXT-68 and AC-EXT-61. The deferred integrations lack end-to-end fixtures. | M8.9, 2026-11-28; orchestrator, owner may revisit |
| D-133 | **M8 documents hardening but does not tag or publish 0.1.0.** M8.11 writes the docs site and CHANGELOG; the `v0.1.0` tag and Central publish await a later decision, after the next RFC. Amends D-74 and R-ROAD-02 | The next RFC comes before the release decision | Owner, 2026-11-28 |
| D-134 | **A module that contributes its own R2DBC `ConnectionFactory`, has scripts under `db/modules/<id>` and has neither a DataSource nor a runner of its own fails with TL0020.** Topolith cannot tell whether the scripts belong to the host's database or the module's, so it runs nothing and names the fix: a Flyway and `FlywayMigrationInitializer` or `SpringLiquibase` bean of the module on its database, or one module DataSource for D-112's runner. A module with a DataSource beside its ConnectionFactory, or a runner of its own, is unchanged. R2DBC is detected by class name and stays optional. Amends D-112 (R-MODE-04, AC-MODE-56) | D-112 acts only when the target database is unambiguous (INV-4); D-113 made a second kind of module-owned connection possible | M8 gate; owner |
| D-135 | **TL0043 also covers `mybatis.type-aliases-package` and `mybatis.type-handlers-package`.** Each entry (comma or semicolon separated) that equals a non-internal module's package, is a parent of it or lies inside it fails startup with TL0043 naming the property and the module: MyBatis loads every class under an alias package and registers every type handler globally, so a `none` or `external` module's classes would load (INV-2). Internal modules (their classes are the host's to load) and the standalone module are exempt; a sibling or non-boundary prefix such as `com.acme.use` against `com.acme.user` is not reached. `mybatis.config-location`'s `<mappers>` is not parsed and stays out of scope. Amends D-114 (R-MODE-04, AC-MODE-60, AC-MODE-61) | The host's single `SqlSessionFactory` (D-113) is built from all `mybatis.*` settings, so these reach module packages as `mapper-locations` does | M8 gate; owner |
| D-136 | **A route Topolith registers for a listed contract that clashes with an existing mapping fails with TL0048, not TL0005.** TL0048 is "a Topolith-registered route clashes with an existing mapping", severity failure; TL0005 keeps its meaning of more than one provider of a contract. The clash is found when the route is registered (before the server starts) against every mapping the host holds, including the routes Topolith registered earlier, by comparing each mapping's text (methods, patterns, params, headers, consumes, produces, custom conditions) with every path-variable name dropped: `/{id}` against `/{key}`, and `{*rest}` against `{*other}`, clash; so do equal mappings. Not detected: mappings that differ in any condition (GET against any method, with and without `params`, `headers`, `consumes` or `produces`), because Spring ranks those by specificity and does not find them ambiguous; variables with different regexes (`{id:\d+}` against `{id:[a-z]+}`) and overlapping patterns that are not equal after the rename (`/a/*` against `/a/{x}`), which are left to Spring's request-time ambiguity check. Amends D-125 (R-EXT-05, AC-EXT-81) | INV-10 forbids a code meaning something its catalog row does not; 0.1.0 is not tagged, so the code is cheap now | M8 gate; owner |
| D-137 | **`IllegalArgumentException`, `IllegalStateException` and `UnsupportedOperationException` are declared on a module route only when the handler's body threw them.** One Spring raised around the handler (argument resolution, "Could not resolve parameter", the reflective call wrapped by `InvocableHandlerMethod`, return-value handling) is undeclared: it takes the path every other undeclared exception takes, the resolver declines, the host's handling answers (a 500 without a Topolith problem, with the `Topolith-Module` header as for any handler response), and its message is never sent. The body's exception is recognised by the advice on the module's contract-implementing bean recording what the handler's own invocation threw in a request attribute, and, for a handler no advice wraps, by a frame of the handler method in the exception's stack. A subclass in an api package, a declared checked exception and `ModuleUnavailableException` are unchanged. An exception thrown on another thread for an async return is not recorded and its stack holds no handler frame, so whether it is declared is unverified: no guarantee. Amends D-117 (R-EXT-04, AC-EXT-73) | These failures exist only because of the topology and have no internal-mode equivalent (INV-6); their messages can carry argument values and handler names | M8 gate; owner |
| D-138 | **An audience is declared with `@Audience` (contract package, RUNTIME) on a handler method, a controller class or a controller package; the nearest replaces the others, `@Audience({})` opts out, one method may name several audiences, and a controller may mix contract and audience methods.** A method that implements a contract method and has an audience fails startup; every per-module decision Topolith makes about a handler (problem translation, `Topolith-*` headers, observation, coverage) is made per `HandlerMethod` through one classification registry (RFC 0003 §1, G-1) | Keeps INV-1; mixed surfaces need no split controllers; type-scoped advice in a mixed class is the one leak, warned about | RFC 0003, 2026-11-28; owner |
| D-139 | **An audience route's source path is `<audience path>/<module id><handler path>`, the id segment forced for 0.1.0; `topolith.audiences.<a>.modules.<id>.path` is reserved and fails startup if set.** Audience methods are re-registered per listed audience with `RequestMappingInfo.mutate().paths(...)`, amending D-44; no `WebMvcRegistrations` (RFC 0003 §2, G-2) | One gateway route per (audience, module), no cross-module clash, no path data in the descriptor; relaxing later is additive | RFC 0003, 2026-11-28; owner |
| D-140 | **A host may be the gateway for several audiences (`topolith.audiences.<a>.gateway.enabled`); per module of its topology that declares the audience it registers one route at the module's client prefix, targeting in-process (internal), own-host HTTP (loopback), the module's endpoint (external) or nothing (none).** Port, forwarded-header handling, SCG settings and rate-limit storage are shared process-wide; an audience on its own port is out of scope (RFC 0003 §3, G-3) | The gateway follows the topology, so moving a module never changes its client path or filters | RFC 0003, 2026-11-28; owner |
| D-141 | **Gateway filters are Spring's `HandlerFilterFunction`s listed by Spring Cloud Gateway Server MVC shortcut names, audience list then module list; Topolith builds the targets itself and resolves names on SCG's public `FilterDiscoverer`/`FilterProperties`.** An unresolved name fails startup (RFC 0003 §4, G-4) | P-5: SCG's filter library and the request/response-rewriting shape already exist; SCG's `forward()` drops rewrites and `http()` can't apply per-module timeouts or loopback faults | RFC 0003, 2026-11-28; owner |
| D-142 | **The internal gateway target forwards a servlet-request wrapper built from the final `ServerRequest` into a buffering response, publishes the body as SCG's client-response stream, records the target hop's server observation, and requires the security filter on `FORWARD`.** Buffered bodies are limited by `gateway.max-body-size`, default 256 KiB (RFC 0003 §5, G-5; spike on SCG Server MVC 5.1.0) | Placement parity: the same rewrites, security decision and observations in-process and over HTTP | RFC 0003, 2026-11-28; owner |
| D-143 | **The module descriptor gains an optional `audiences` list of names, written by the processor; a host's internal modules are checked against their classes.** The actuator `topolith` endpoint publishes each audience's routes, resolved prefixes, targets and filters (RFC 0003 §6, G-6) | A gateway cannot read an external module's classes; D-27 keeps the field additive | RFC 0003, 2026-11-28; owner |
| D-144 | **No `AudienceAdvice`: an audience's error shape is the module's own `@ControllerAdvice`; an audience handler with no `@ExceptionHandler` for `ModuleUnavailableException` gets a startup warning, not a failure** (RFC 0003 §7, G-7) | Advice already runs wherever the module does; a host's own `HandlerExceptionResolver` may handle it invisibly | RFC 0003, 2026-11-28; owner |
| D-145 | **A gateway host answers 404 to direct requests on its own audiences' source paths; its loopback hop carries a random per-start key that the gateway adds and strips from every client request, never leaving the process.** Proxied hosts are protected by token pass-through validated as a resource server; Topolith ships no cross-host gateway-signed header (RFC 0003 §8, G-8) | Nobody skips a gateway's filters in the monolith, and loopback tests the same bypass rule as internal; a cross-host signed header would be a custom protocol (INV-8) | RFC 0003, 2026-11-28; owner |
| D-146 | **Gateway audiences ship in 0.1.0 on servlet hosts (owner moved them from 0.2); out: a source path override, per-audience ports, OpenAPI groups, WebSocket/SSE, reactive gateways hosting modules, generated configuration for other gateways** (RFC 0003 §9, G-9) | Keeps the first cut to what the spike proved | RFC 0003, 2026-11-28; owner |
| D-147 | **The gateway module may use the D-109 internal seam**, including endpoint, timeout and loopback fault logic; its base package is `io.github.rey5137.topolith.spring.cloud.gateway` (R-BUILD-02, AC-BUILD-17, AC-BUILD-19). Amends D-109 | Reuse the existing shared seam and enforce SCG's package boundary | M9.1 review; owner |
| D-148 | **An invalid `@Audience` name fails startup with TL0050; an invalid `topolith.audiences.<name>` key fails startup with TL0052** (R-AUD-01, R-AUD-02) | Give both invalid-name cases unambiguous diagnostics | M9.1 review; owner |
| D-149 | **A host lists an audience by a `topolith.audiences.<name>` entry; a missing, blank or non-`/`-prefixed `path` fails startup with TL0053** (R-AUD-02) | Do not silently ignore an incomplete audience entry | M9.1 review; owner |

| D-150 | **Startup audience checks inspect internal module classes, independently of beans.** TL0060 and class-based TL0050 cases read classes in the directory or JAR containing the module descriptor, using the processor's handler and precedence rules for every concrete controller, including inactive profiles and conditions; other classpath roots, anonymous and local classes are skipped. An interface method's audience applies unless the implementing method declares its own. The TL0050 check for an unowned handler bean, including a host controller, runs only when a `RequestMappingHandlerMapping` exists; non-web contexts skip that bean check (R-AUD-01, AC-AUD-01, AC-AUD-03, AC-AUD-24) | Descriptor validation must not vary with profiles, web environment or proxies | M9.2 review; owner |
| D-151 | **A gateway client prefix clashes (TL0053) with another gateway route's client prefix, a source prefix this host maps (`<audience path>/<id>` of an internal or loopback module declaring a listed audience) or any module's `/<id>` contract prefix; an external module's source prefix lives on its provider and does not clash.** A `none` module's prefix is not checked, as it has no route (R-AUD-03) | The default `gateway.path` is the audience path, so a gateway that proxies external modules keeps their client paths equal to the provider's; an internal or loopback module under the default would map one path twice | M9.5 build; owner |
| D-152 | **A loopback or external gateway target is SCG Server MVC's proxy handler (`ProxyExchangeHandlerFunction` over `RestClientProxyExchange`) with a per-module client carrying the module's endpoint, R-EXT-03 timeouts, Boot group settings and, for loopback, R-EXT-10 injection on the module's own fault sequence; it follows no redirects. A transport failure reaches the route's filters as the exception and is answered outermost: 504 after a timeout, 502 after another transport failure, 503 when LoadBalancer has no instance; any status the target answers passes through** (R-AUD-03) | SCG's `http()` shares one client, so per-module timeouts and faults need Topolith's client; keeping SCG's proxy keeps its header filters and response attributes; answering failures outermost lets `Retry` and `CircuitBreaker` filters see them | M9.5 build; owner |
| D-153 | **The keys of an audience gateway that is not enabled are not read, so their paths and module keys are not checked; an invalid `gateway.enabled` value fails with TL0052, as other invalid audience configuration does** (R-AUD-03) | One shared configuration can enable an audience's gateway in one host while every other host starts unchanged | M9.5 build; owner |
| D-154 | **A Topolith gateway needs a servlet web application with SCG Server MVC enabled. An enabled gateway in a non-web host fails startup with TL0056 naming Spring MVC; one without SCG Server MVC, `topolith-spring-cloud-gateway` or Boot's HTTP client support (`HttpClientSettings`) fails with TL0056 naming it; one whose SCG Server MVC is switched off by `spring.cloud.gateway.server.webmvc.enabled=false` fails with TL0056 and Topolith registers no route. On a reactive host TL0028 takes precedence over every TL0056, whatever the classpath.** These checks run once the web application type is known (R-AUD-03) | No gateway silently does nothing, and none runs without SCG's header filters; a reactive host's real problem is its stack, not a missing servlet library (INV-4) | M9.5 review; owner |
| D-155 | **If multiple discovered operations bind a shortcut entry, TL0057 names every candidate declaring class; built-in-only collisions retain SCG precedence.** Different arities do not collide (R-AUD-04) | Avoid silently selecting an adopter filter (INV-4) | M9.6 review; owner |
| D-156 | **Amends D-142. `gateway.max-body-size` limits only bodies a filter buffers, in every placement: a request body is counted from the route's first filter until the target is entered, a response body from the target's answer until the filters return; a urlencoded `POST` body the container parses into parameters while a filter reads counts by its declared length, or without one its fields' encoded size; past it the request answers 413 and the response 502, and the over-limit failure is unchecked so SCG `Retry` does not retry it. The internal target streams the request body from the final servlet request, lazily, and captures the target's whole response, unlimited, in segmented buffers; it publishes that body as SCG's client-response stream and returns a `GatewayServerResponse` with mutable headers.** An invalid or negative value fails with TL0052 (R-AUD-05) | A cap only in-process breaks placement parity (G-5); streaming the response in-process would commit it before response filters, `Retry` or `CircuitBreaker` run, or need an async dispatch that bypasses the `FORWARD` security chain; the capture is sized by the module, not the client. Supersedes RFC 0003 §5's "keep streaming" for internal responses | M9.7; owner |
| D-157 | **An audience handler of an internal module that an enabled gateway route reaches, returning `DeferredResult`, `Callable`, `CompletionStage`, `WebAsyncTask`, `ResponseBodyEmitter` (or `SseEmitter`), `StreamingResponseBody`, a reactive type or a `ResponseEntity` of one, or declared as a Kotlin `suspend` function, fails startup with TL0062 naming the handler and the route. At runtime an internal target whose handler started asynchronous processing completes it and answers 502.** A non-gatewayed or loopback module is not checked (R-AUD-05) | A forward returns before asynchronous processing ends, so the captured response would be empty; reactive types and `suspend` functions are asynchronous in Spring MVC the same way | M9.7; owner |
| D-158 | **The internal target's request headers are the final ones through SCG's request header filters, as SCG's proxy sends them to an HTTP target, the Host kept. Its parameters are those the HTTP target hop sees: the final query only while SCG's `FormFilter` bean is present, the body staying readable; otherwise the query plus the urlencoded fields of a `POST` body, parsed up to `server.tomcat.max-http-form-post-size` (oversized: 413). A `multipart/*` request to an internal target answers 415 and is logged. A target that sends an error or fails before committing gets the host's last registered global error page (Boot's `spring.web.error.path` with the dispatcher servlet path included) by an `ERROR` dispatch with the servlet error attributes, as Tomcat dispatches it after the HTTP hop, when an `ErrorPageRegistrar` registers error pages; without one the captured status stands, without Tomcat's error report body. Error pages registered per status or exception are not mirrored.** The internal target relies on Tomcat: its form size and its dispatcher-type request attributes (R-AUD-05) | Parity with the loopback hop, which SCG's proxy sends through its request header filters and whose container runs SCG's form filter and its error pages; Tomcat closes the response with `getWriter()` after every forward, so the writer's charset joins the Content-Type only once the writer is used before the commit; a multipart body cannot be parsed again from a consumed stream. SCG 5.1.0's form filter loses the last field value of a body `ModifyRequestBody` rewrote, in both placements, so tests pin cross-placement equality there | M9.7; owner |
| D-159 | **TL0058 rejects on every Topolith gateway route (D-166) the built-in filters `Uri` and `RequestHeaderToRequestUri`; adopter filters are not checked.** Both set the URL SCG sends the request to, which Topolith's target decides in every placement, so SCG's request-URL attribute is ignored (SCG's `lb` is no shortcut, so TL0057 already rejects it). Every other built-in family acts only on the `ServerRequest` or `ServerResponse` the internal target honours; the header, parameter, path, request and response body and `CircuitBreaker` families were run in both placements, and AC-AUD-20 (M9.8) runs every family (R-AUD-05) | No filter may silently do nothing in any placement (G-5); amended by D-166 | M9.7; owner |
| D-160 | **Private loopback key and source-path gate (R-AUD-06)** | See D-160 below | M9.8 sub-step 1 |
| D-161 | **Two-placement servlet test base (R-TEST-05)** | See D-161 below; amends D-80 | M9.8 sub-step 2 |
| D-162 | **JDK HTTP client custom Host difference (R-AUD-05)** | See D-162 below | M9.8 sub-step 2 |
| D-163 | **Once-per-request filter markers belong to a target hop (R-AUD-05)** | See D-163 below | M9.8 sub-step 3 |
| D-164 | **Audience actuator table (R-VAL-05, AC-AUD-25)** | See D-164 below; extends D-35 | M9.9 |
| D-165 | **Gateway paths resolve within the dispatcher servlet path (R-AUD-06)** | See D-165 below; extends D-82 | M9 gate; owner |
| D-166 | **TL0058 on every Topolith gateway route (R-AUD-05)** | See D-166 below; amends D-159, D-162 | M9 gate; owner |
| D-167 | **Audience routes are Spring MVC only (TL0028); audience filters resolve for `none` modules; literal path segments** | See D-167 below; amends D-139, TL0028 | M9 gate; owner |
| D-168 | **A host route under a served gateway client prefix fails with TL0053** | See D-168 below; amends D-151 | M9 gate; owner |
| D-169 | **Per-audience gateway request matcher, and servlet-path-safe matchers** | See D-169 below; extends D-139, D-165 | M9 gate; owner |
| D-170 | **An AOT build records each module's resolved mode, `expose` set, listed audiences and external `service-id`; with AOT on, a runtime value that differs fails startup naming the module, the recorded and the runtime value. Endpoints, timeouts and resilience settings stay runtime. An AOT host runs with `spring.cloud.refresh.enabled=false` (refresh on fails the build) and Topolith adds each `service-id` to `spring.cloud.loadbalancer.eager-load.clients`** (RFC 0004 N-1; spike on Spring Cloud 2026.0.0) | Generated bean definitions fix activation at build time (INV-9); Spring Cloud cannot generate `RefreshScope` beans or LoadBalancer child contexts for ids unknown at build time. Amends D-5. Extended by D-188 | RFC 0004, 2026-12-01; owner |
| D-171 | **Under AOT, D-128's listed `provides` set and each descriptor's content are generated code; a native host never reads `package-info.class`, and an AOT host with a hand-written descriptor and no generated set fails the build** (RFC 0004 N-2) | A native image has no class files to parse; failing at build time beats a native host that silently drops listed contracts. Extends D-128 | RFC 0004, 2026-12-01; owner |
| D-172 | **A `RuntimeHintsRegistrar` hints, for every module that is not `none`, the descriptor resources, the by-value JDK proxies, the members `Resilience4jAdapter` reads reflectively, Jackson binding for contract and event types, declared exceptions and ProblemDetail mapping, and the actuator payloads; a `none` module contributes no hint, checked on the generated hint files** (RFC 0004 N-3) | INV-2 covers hints; external modules need them too. The spike's native host failed with TL0041 without the Resilience4J hints | RFC 0004, 2026-12-01; owner |
| D-173 | **A new `topolith-maven-plugin` module adds a `topolith:verify` goal, bound to `verify`, that checks a hand-written descriptor's `package`, `provides`, `requires`, `audiences` and `publishes` against the module's compiled classes, failing per mismatch; Gradle is later** (RFC 0004 N-4) | An AOT host can no longer catch a wrong hand-written descriptor at startup. Lifts D-19 | RFC 0004, 2026-12-01; owner |
| D-174 | **Native support covers the servlet stack, `topolith-spring-cloud`, audiences and events, and CI tests it: a native job builds `samples/hosts/monolith` and runs the payment contract tests against the binary, a JVM job runs them with `spring.aot.enabled=true`, on a runner with at least 7 GB. Every native exception is listed in the roadmap; the first two are no refresh and service ids fixed at build time (D-170)** (RFC 0004 N-5) | Untested native support is not support; the spike's native build peaked at 5.15 GB | RFC 0004, 2026-12-01; owner |
| D-175 | **`@TopolithEvent` (public, `@Incubating`, type-level) marks an event type in a module's api packages; the processor records the optional descriptor fields `publishes` and `listens`. A misplaced marker, a listener on an undeclared module's event and an event type that does not round-trip as JSON (as D-119 checks contracts) fail** (RFC 0004 E-1) | The marker sits on the type already in the api package, so there is no second list to keep in sync; D-27 keeps the fields additive | RFC 0004, 2026-12-01; owner |
| D-176 | **A listener for another module's `@TopolithEvent` must be `@ApplicationModuleListener` or `@TransactionalEventListener(phase = AFTER_COMMIT)` with `@Async`, in every mode including the monolith; anything else fails startup. Order is not guaranteed and listeners must tolerate duplicates; same-module listeners are unaffected** (RFC 0004 E-2) | INV-6: internal-mode tests must not pass on synchronous behaviour that breaks once the module is extracted | RFC 0004, 2026-12-01; owner |
| D-177 | **Delivery follows placement (RFC 0004 E-3's table). A loopback module's in-process copy is suppressed by an `EventListenerFactory` decorator ordered before Spring Modulith's externalization listener factory: a crossing listener accepts only events the inbound delivers (an `ApplicationEvent` subtype checked in `shouldHandle`), and an externalizer never accepts an inbound copy. Resubmitting a failed inbound publication goes by listener id and skips the decorator** (RFC 0004 E-3; spike on Spring Modulith 2.2.0) | Replacing Modulith's multicaster would fork its registry; without the externalizer guard a loopback event is externalized twice. Builds D-120 | RFC 0004, 2026-12-01; owner |
| D-178 | **`EventTransport` (public, `@Incubating`, `io.github.rey5137.topolith.spring.boot`) hands over a serialized envelope (event type, module id, payload, D-90 context headers) from the outbox and registers inbound subscriptions; more than one transport bean without `topolith.events.transport=<bean name>` fails startup** (RFC 0004 E-4) | One SPI for every broker; Topolith never picks a winner (INV-4) | RFC 0004, 2026-12-01; owner |
| D-179 | **A host with a transport externalizes every `@TopolithEvent` of its internal modules, to the event type's name unless `topolith.events.destinations.<type>` says otherwise, and needs Spring Modulith's persistent Event Publication Registry (no opt-out). The Modulith adapter supplies Topolith's `EventExternalizationConfiguration`; a host-defined one fails unless it composes Topolith's. The Cloud Stream adapter is an `EventExternalizationTransport` over `StreamBridge` run by Modulith's `EventExternalizerModuleListener`, tested against each supported Modulith version; amended by D-198** (RFC 0004 E-5) | A publisher host cannot see listeners in other services, a per-host list loses events silently, and RFC 0001 §7 rules out Topolith's own outbox. The spike showed the send after commit and the resubmission of a failed send | RFC 0004, 2026-12-01; owner |
| D-180 | **For each event its internal modules listen to whose publisher is not internal in the same host, a host subscribes through the selected transport: Kafka (consumer group `spring.application.name` plus the module), AMQP (a queue per host and module) or Cloud Stream (a functional consumer). The inbound restores the D-90 context and republishes the event in a local transaction, so the registry records it per listener; the broker ack follows the commit, giving at-least-once delivery** (RFC 0004 E-6) | The registry then owns redelivery, the same as for in-process events. Amends RFC 0001 §7's adapter list | RFC 0004, 2026-12-01; owner |
| D-181 | **The version handshake (R-VAL-04) also reports the events a host externalizes and its transport; a listener's host whose publisher does not externalize a listened event, or uses another transport, warns once per event** (RFC 0004 E-7) | A warning, not a failure: the remote host may be mid-deploy | RFC 0004, 2026-12-01; owner |
| D-182 | **Startup fails, naming the publisher, the listener and what is missing, on a crossing event with no transport on either side (D-120's code), no inbound for a subscribed event, the in-memory transport outside a test or with an `external` crossing, and the D-175, D-176, D-178 and D-179 checks** (RFC 0004 E-8) | No silently lost event in any placement | RFC 0004, 2026-12-01; owner |
| D-183 | **`topolith-spring-test` ships an in-memory `EventTransport` that JSON round-trips every envelope through the real inbound path and can inject duplicates and reordering; by-value checks apply to events in internal mode (D-119); the Kafka and AMQP adapters get Testcontainers tests and the Cloud Stream adapter its test binder** (RFC 0004 E-9) | The placement test and the mode matrix cover crossing events without a broker | RFC 0004, 2026-12-01; owner |
| D-184 | **Native images and mode-aware events ship in 0.1.0 as M10 (native and AOT) then M11 (events); RFC 0001 §10's 0.2 and 0.3 rows for them fold into 0.1.0** | Events add types that need hints, so native goes first; 0.1.0 is not tagged (D-133). Amends D-5, D-19, D-120 | RFC 0004, 2026-12-01; owner |
| D-185 | **Verify dependencies from compiled references; see below** | Optional annotation | M10.5; owner |
| D-186 | **Generated descriptor snapshot; see below** | R-AOT-02 | M10.3; builder |
| D-187 | **Pre-generated contract proxies; see below** | R-AOT-02, INV-6 | M10.6d; owner |
| D-188 | **AOT-recorded wiring and the internal seam; see below** | R-AOT-01, R-AOT-02, AC-BUILD-17, INV-4, INV-9 | M10 gate; owner |
| D-189 | **Test-time event publication parity; see below** | R-EVT-01, R-TEST-04, INV-2, INV-6 | M11.2, 2026-12-02; owner |
| D-190 | **Event transport contract; see below** | R-EVT-04, INV-4 | M11.3; owner |
| D-191 | **Event context captured at publication; see below** | R-EVT-06, INV-6 | M11.3; owner |
| D-192 | **Module-scoped inbound copies; see below** | R-EVT-03, INV-2, INV-6 | M11.3; owner |
| D-193 | **Named event subscribers; see below** | R-EVT-06, AC-EVT-33 | M11.3; owner |
| D-194 | **Deterministic in-memory event delivery; see below** | R-EVT-04, AC-EVT-22, INV-6 | M11.3; builder |
| D-195 | **Listener-scoped asynchronous event context; see below** | R-EVT-03, INV-6, INV-7 | M11.3; builder |
| D-196 | **Kafka inbound retries without exhaustion; see below** | R-EVT-06, AC-EVT-35 | M11.4; builder |
| D-197 | **Supported Modulith line; see below** | R-EVT-05, AC-EVT-28, AC-EVT-29 | owner, 2026-12-02 |
| D-198 | **Cloud Stream transport and shared envelope codec; see below** | R-EVT-04..06 | M11.5; owner, 2026-12-02 |
| D-199 | **Outbound preparation failure is TL0080; see below** | R-EVT-04..05, INV-10 | owner, 2026-12-02 |
| D-200 | **One handshake per exposed module; broker per destination; see below** | R-VAL-04, R-EVT-04, INV-2, INV-4, INV-7 | M11.6, 2026-12-03; owner |
| D-201 | **Mock external publishers use a test stub transport; see below** | R-EVT-04, R-EVT-06 | owner, 2026-12-03 |
| D-202 | **The transport SPI subscribes every subscription in one batch call; see below** | R-EVT-04, R-EVT-06, INV-4 | owner, 2026-12-03 |
| D-203 | **Every host with a selected transport needs durable delivery, checked in topolith-spring-boot; see below** | R-EVT-05, R-EVT-06, INV-4, INV-10 | owner, 2026-12-03 |
| D-204 | **`@TopolithEvent` marks only a record or a final, concrete top-level or static nested class; anything else fails with TL0068, at compile time, in `topolith:verify` and at startup; see below** | R-EVT-01, R-EVT-03, INV-4, INV-6, INV-10 | owner, 2026-12-03 |
| D-205 | **AMQP adapters share one durable fanout exchange and one `<destination>.<group>` queue; see below** | R-EVT-06, AC-EVT-34, AC-EVT-39, D-200 | owner, 2026-12-03 |
| D-206 | **After Cloud Stream binds Topolith's bindings, Topolith verifies them: a listener fails startup with TL0077 and a publisher with TL0080, except that a publisher whose broker is unreachable starts and its sends fail; see below** | R-EVT-06, AC-EVT-39, D-198, D-199, D-203, D-205, INV-4 | owner, 2026-12-03 |
| D-207 | **`org.springframework.amqp..` is also allowed in the Cloud Stream module, only for D-206's Rabbit binder check, which loads only with the Rabbit binder; see below** | AC-BUILD-27, D-206, INV-7 | owner, 2026-12-03 |
| D-208 | **The contract-type rule (D-56) also checks every non-static field of each type a descriptor `publishes`** | R-ARCH-02, AC-ARCH-38, Q-35, D-188 | owner, 2026-12-03 |
| D-209 | **Tag and publish 0.1.0 (M0–M11 plus D-208) to Maven Central.** Ends D-133's hold | All planned milestones are verified; no open question remains | Owner, 2026-12-03 |
| D-210 | **Release 0.2.0 takes RFC 0001 §10's 0.4 row (extraction report, topology as configuration, Kubernetes output) as M12 (report from bytecode), M13 (recorded evidence), M14 (topology file) and M15 (Kubernetes output and release); legacy adoption becomes 0.3.** The report goes first | The 0.2 and 0.3 rows shipped in 0.1.0 (D-184); the report needs nothing from the topology file and is the part adopters cannot build themselves | RFC 0005, 2026-12-05; owner |
| D-211 | **`topolith:report -Dtopolith.module=<id>` runs in a host project, reads its runtime class path without starting a context, models one module moved to another process (or the peers of `-Dtopolith.target=<deployable>`), and writes `target/topolith/report/<id>.md` and `<id>.json` (`report-version: 1`); `-Dtopolith.report.fail-on=blocker` fails the build, default `none`** (RFC 0005 R-1) | A decision tool should not need the module's database or infrastructure; JSON lets CI keep a module extractable | RFC 0005, 2026-12-05; owner |
| D-212 | **Report findings are blockers (frozen non-API reference, prohibited contract or event type, unroutable contract method, exact shared-table match), costs (call becomes remote, call in a transaction, call in a loop, event starts crossing) and info (required peer, audience route moves). A blocker comes only from a rule Topolith already enforces or an exact table-name match; anything inferred is a cost. The report states what bytecode cannot see** (RFC 0005 R-2, R-5) | A false blocker would teach adopters to ignore the report | RFC 0005, 2026-12-05; owner |
| D-213 | **The call recorder ships in 0.2.0: an `ObservationHandler` on `topolith.module.call` in `topolith-spring-test`, on with `topolith.test.record-calls=true`, writing `target/topolith/calls/<test class>.jsonl`; the report adds chatty calls (above `topolith.report.chatty-threshold`, default 10, per root call), bounce-back call chains and measured volume, each naming its test** (RFC 0005 R-3) | Chatty calls and call chains are the costs adopters underestimate most, and bytecode cannot rank them | RFC 0005, 2026-12-05; owner |
| D-214 | **The topology file model and checks and the report analysis live in a new build-time module `topolith-tooling` (JDK, `topolith-core`, ASM, SnakeYAML) behind an `@Incubating` API; `topolith-maven-plugin` is a thin front end, and an ArchUnit rule keeps `topolith-tooling` off every runtime module** (RFC 0005 R-4) | A Gradle task or a JUnit call can reuse it; `topolith-core` stays JDK-only and the runtime never parses YAML (INV-7) | RFC 0005, 2026-12-05; owner |
| D-215 | **`topology.yml` (default at the Maven multi-module root, `version: 1`) lists deployables, each with a module map mirroring `topolith.modules.<id>.*` (mode, `expose`, `remote`), an optional `service-id`, `url` and `port`; `service: <deployable>` points an external module at a deployable of the file. Timeouts, resilience and audiences stay in host configuration** (RFC 0005 T-1; replaces RFC 0001 §9's lists) | The keys and docs adopters already use; lists cannot carry exposure or a per-module remote | RFC 0005, 2026-12-05; owner |
| D-216 | **`topolith:generate` (phase `generate-resources`, deployable `topolith.deployable`, default the artifact id) checks the file against the host's class path and the other deployables and writes `META-INF/topolith/topology.properties`; a missing or unknown module, a `service:` naming no internal exposed deployable, a required module `none` in the deployable, and an invalid file fail the build. No goal reads another host's build; a host without the goal or the resource is unchanged** (RFC 0005 T-2, T-3, T-5). Phase and output: Superseded by D-245. | INV-3 and INV-4 at build time and across processes; the file is in the JAR before AOT, so D-170 covers it unchanged (INV-9) | RFC 0005, 2026-12-05; owner |
| D-217 | **The generated resource is the lowest-precedence property source. A packaged config file setting a generated key to another value fails startup naming both values and origins; the same value is allowed; outside sources (command line, system properties, environment, test property sources) win and the `topolith` actuator endpoint shows each mode's origin** (RFC 0005 T-4) | No silent winner inside the artifact (INV-4), while operators, the mode matrix and container tests keep Boot's ordering | RFC 0005, 2026-12-05; owner |
| D-218 | **With `<kubernetes>true</kubernetes>`, `topolith:generate` writes a `Service` (named by the `service-id`, port default 8080, selector `app.kubernetes.io/name`) and a Helm values fragment with the `topolith.modules` map per serving deployable; no chart, `Deployment`, `Ingress` or probes** (RFC 0005 K-1, K-2) | Topolith writes only what the topology decides, so names cannot drift; image, resources and rollout differ per adopter | RFC 0005, 2026-12-05; owner |
| D-219 | **Loop calls; see below** | Common chatty calls | RFC 0005 spike 1, 2026-12-05; owner |
| D-220 | **Report input and index shape; see below** | Reusable analysis | M12.2, 2026-12-05 |
| D-221 | **Structured findings; see below** | Writer equivalence | M12.3, 2026-12-05 |
| D-222 | **Fixed bytecode visibility limits; see below** | Analysis limits | M12.4, 2026-12-05 |
| D-223 | **Named finding evidence and report versioning; see below** | CI consumers | M12 gate, 2026-12-05; owner |
| D-224 | **Unroutable and shared-table findings follow the runtime; near misses are costs; see below** | No false blockers (R-REP-04) | M12 gate, 2026-12-05 |
| D-225 | **Unreadable inputs are listed in `inputs.unreadable`; `fail-on=blocker` fails on them with TL0083; see below** | A partial read must not pass the gate | M12 gate, 2026-12-05; owner |
| D-226 | **Internal-only recorder; see below** | Reliable parent links | M13.1, 2026-12-05; owner |
| D-227 | **Recorder rows and lifecycle; see below** | Per-test, per-root evidence | M13.1, 2026-12-05 |
| D-228 | **Recorded findings and attribution; see below** | No false precision | M13.1, 2026-12-05 |
| D-229 | **Reuse TL0083 for malformed recordings; see below** | Recorded input must be usable | M13.1, 2026-12-05 |
| D-230 | **Explicit attribution** | No guessed test ownership | M13.4, 2026-12-06; owner |
| D-231 | **Recorded file v2** | Audit and run provenance | M13.4, 2026-12-06; owner |
| D-232 | **TL0084 coverage failures** | Incomplete differs from unreadable | M13.4, 2026-12-06; owner |
| D-233 | **Bounded finalization** | Class, launcher and run verification | M13.4, 2026-12-06; owner |
| D-234 | **Coordinator run ownership** | One Maven opt-in, no stale evidence | M13.4, 2026-12-06; owner |
| D-235 | **Recorder-only adapters** | Attribution without changing host semantics | M13.4, 2026-12-06; owner |
| D-236 | **HTTP recording redirect guard** | Opt-in guard and one context warning | M13.6, 2026-12-06; owner |
| D-241 | **Topology source placement and defaults; see below** | Resolves spike 3 | M14.1, 2026-12-07; owner |
| D-242 | **Packaged origins and conflict comparison; see below** | No silent packaged winner | M14.1, 2026-12-07 |
| D-243 | **Topology diagnostic groups; see below** | One code per repair | M14.1, 2026-12-07 |
| D-244 | **Topology schema and generated metadata; see below** | Stable build input | M14.1, 2026-12-07 |
| D-245 | **Generation after compile; see below** | Host-defined descriptors | M14.3, 2026-12-07; owner |
| D-246 | **Extraction target placement; see below** | Co-located peers | M14.5, 2026-12-07; owner |
| D-247 | **Generated topology ownership** | See D-247 below | M14 gate, 2026-12-07; owner |
| D-248 | **Packaged conflict validation timing** | See D-248 below | M14 gate, 2026-12-07; owner |
| D-249 | **Referenced discovery groups** | Every member serves each referenced module | M14 gate, 2026-12-07; owner |
| D-250 | **Separate report target** | Four-component options and report version 1 | M14 gate, 2026-12-07; owner |
| D-251 | **Shared Service selector** | One Service spans deployables sharing an id | M15.1, 2026-12-07; owner |
| D-252 | **TL0092 for invalid Kubernetes names** | Report the violated rule | M15.1, 2026-12-07; owner |
| D-253 | **Selection-scoped Kubernetes checks** | Own group only; goal deletes the stale pair up front | M15 gate, 2026-12-07; owner |
| D-254 | **Tag and publish 0.2.0 (M12–M15) to Maven Central** | M15 verified; changelog dated 2026-12-07 | Owner, 2026-12-07 |
| D-255 | **Release 0.3.0 is RFC 0001 §10's legacy-adoption row as M16 (module configuration files), M17 (`topolith:adopt`), M18 (data-ownership checks) and M19 (pilot, docs and release); Gradle stays out of scope** (RFC 0006) | The goal's step 3 targets M16's file; data ownership needs the M13 observation and lands before the pilot exercises it | RFC 0006, 2026-12-08; owner |
| D-256 | **A module's defaults live in `config/modules/<id>.yml` (or `.properties`, with `<id>-<profile>` variants) at its descriptor root; the topology post-processor adds it only for `internal` and `loopback` modules, below every config-data source and the generated topology, in host module order, named after the module and resource** (RFC 0006 C-1, C-2) | Boot never reads the path itself, so a `none` or `external` module contributes nothing (INV-2) and a host value always wins | RFC 0006, 2026-12-08; owner |
| D-257 | **Startup fails when a module configuration file sets a key outside `<id>.`, and when any module's descriptor root carries a root `application.*` or `config/application*` resource, whatever its mode** (RFC 0006 C-3) | Any other key changes the whole host; a root config file shadows another copy silently (INV-4) | RFC 0006, 2026-12-08; owner |
| D-258 | **`topolith:adopt -Dtopolith.module=<id>` (contract package from `-Dtopolith.adopt.api` or a single `api` subpackage) reads one service's classes, resources and effective POM, reports each checklist step as `DONE`, `TODO` or `NOT_APPLICABLE` in `target/topolith/adopt/<id>.json` and `.md`, and fails under `-Dtopolith.adopt.fail-on=todo`, default `none`** (RFC 0006 A-1, A-2, A-4) | Shows how far a service is from bundling without a host, including the `/<id>` URL change | RFC 0006, 2026-12-08; owner |
| D-259 | **`-Dtopolith.adopt.apply=true` writes only the descriptor `package-info.java` and moves `db/migration` to `db/modules/<id>`, with `<id>-history.sql` copying the existing migration history to the module's tracking table; it refuses when a target exists and never edits POMs, classes or configuration** (RFC 0006 A-3) | The other steps carry decisions a tool would make silently; the history copy keeps an existing database from running migrations twice | RFC 0006, 2026-12-08; owner |
| D-260 | **A module owns the tables its managed entities map and its `db/modules/<id>` migrations create. In tests `topolith-spring-test` wraps each `DataSource` and, under `topolith.test.data-ownership` (`fail` by default, `warn`, `off`), fails a statement a module runs against another module's table. Attribution uses the current `topolith.module.call` observation, then the matched served contract provider, then the current Spring transaction's opener, then the innermost module frame** (RFC 0006 O-1, O-2, D-282 through D-284) | A `DataSource` listener sees JPA, JDBC and jOOQ alike; test-only keeps parsing and the parser off production | RFC 0006, 2026-12-08; owner |
| D-261 | **A statement the parser can't read is counted and named in the test summary and fails only with `topolith.test.data-ownership.unparsed=fail`** (RFC 0006 O-2) | Vendor SQL the parser can't read would otherwise block the whole check; counting keeps it visible | RFC 0006, 2026-12-08; owner |
| D-262 | **Frozen table access uses a `table` line in `META-INF/topolith/baseline/<id>.txt`, shrink-only, malformed lines TL0030** (RFC 0006 O-3, D-287, D-288) | One baseline format and one failure code (D-4, P-4) | RFC 0006, 2026-12-08; owner |
| D-263 | **In a recording build the ownership listener also records cross-owner hits; `topolith:report` adds them as `SHARED_TABLE` findings with `source: recorded`, calling site and count, an additive format change** (RFC 0006 O-4) | Completes the runtime side RFC 0005 deferred | RFC 0006, 2026-12-08; owner |
| D-264 | **The pilot is `samples/legacy/inventory-service`, a legacy-shaped service checked by `topolith:adopt` against a committed expected report, and its adopted copy `samples/legacy/inventory` running standalone and in the monolith with the same contract tests** (RFC 0006 P-1) | Tracked files can't name a real legacy repo; the sample proves RFC 0001 §10's success criterion in CI | RFC 0006, 2026-12-08; owner |
| D-265 | **Reserve host prefixes in module config (see below)** | Host-wide keys | M16.1, 2026-12-08; owner |
| D-266 | **Fail on late mode changes for modules shipping config** | Mode and files agree | M16.1, 2026-12-08; owner |
| D-267 | **Longest module id wins in a shared root** | A file has one owner | M16.2, 2026-12-08; owner |

### D-226 — Record internal calls only

Amended by D-230: explicit recorder continuations extend the parent definition; mode exclusions remain.

M13.1, 2026-12-05; owner. RFC 0005 spike 2 found that an internal call's observation links a nested callback to its
parent and outermost module-call root. In loopback, the provider's HTTP server thread loses that link without
Micrometer Tracing. The recorder therefore records internal calls only. INV-6 requires the same call graph in every
mode, so recording the monolith internally finds the graph costs that loopback would exercise.

Skip a call involving a loopback or external module as caller or callee, and its observable module-call descendants;
do not emit even volume-only rows for those calls. A `none` module likewise has no entry (INV-2). `_host` may call an
internal module. This choice keeps every row usable for root and bounce-back analysis instead of introducing a
second, partly linked row shape. Independent internal chains can still record; they claim nothing about a missing
HTTP ancestor. R-REP-03 must describe this coverage and must not infer a chatty or bounce-back finding across that
gap. Recording and findings are the same with or without tracing on the classpath.

Rejected alternatives: a Topolith header naming the root would change the main-code wire protocol, could be
stripped at security gateways and would still leave external-mode calls unjoined. Linking through tracing when
present would make results depend on the classpath; without tracing a missing finding would read as "no problem",
against R-REP-04. Neither is needed to measure the internal graph. The owner authorized M13.1's spec work after
the spike gate on this basis; no main-code propagation change is part of M13.

Root means the outermost `topolith.module.call` in the complete observation ancestor chain, skipping other names.
A bounce-back's callee is an ancestor module-call's caller. In-transaction is
`TransactionSynchronizationManager.isActualTransactionActive()` at observation start, the D-2 counter's condition;
spike 2 found no transaction key in `ModuleCallContext`.

### D-227 — Recorder evidence shape and lifetime

Amended by D-231 (v2 format/audit), D-233 (lifecycle) and D-234 (run ownership/location); the v1 history below is
superseded for new recordings. Public names, tuple counts, root ordinals, ordering and privacy rules remain.

M13.1, 2026-12-05. R-TEST-07 fixes the JSONL vocabulary: `test`, `caller`, `callee`, `contract`, `method`, `count`,
`largest-per-root`, `in-transaction`, `roots` and `nested`, one row per test and caller/callee/contract/method tuple.
The filename is the concrete test class's binary name; the test is that name plus `#` and its method name.
Parameterized and repeated invocations aggregate under that method, while concrete mode-matrix subclasses remain
distinct. The contract is fully qualified and the method is its simple name, matching D-87: overloads deliberately
share counts, because the observation cannot distinguish them. No arguments, results or request-specific values
are recorded.

`roots` holds a count per test-local root ordinal shared across caller rows; `largest-per-root` caches the tuple's
maximum, and root counts sum to its total. A lone maximum cannot combine several callers within one root or tell
whether an unrelated caller's busiest root crossed the selected extraction boundary. Per-root counts can, without
new main-code observation keys or tracing. `nested` holds each matching ancestor-to-callback module chain and its
count; full paths preserve multi-hop bounce-backs without inferring them from row order. Starts count even when
the call throws. The transaction flag is read on start as D-226 specifies.

Only per-test setup, execution and teardown are measured. Startup and class fixtures are outside the test identity.
Off registers no recorder and touches no files; enabled observations with no eligible calls produce an empty class
file. Each enabled class run invalidates its old evidence and atomically replaces its own file after each invocation,
including failed tests. Aggregate repeated invocations only within that run, release state after its defined
lifecycle, and isolate concurrent tests and classes. This prevents cached contexts and reruns from inflating counts.
Temporary output is cleaned on failure and on the next same-class run after interruption; I/O failure fails the
test naming the file rather than silently losing evidence. Recording never asserts that the entire suite ran.

### D-228 — Recorded costs and grouped volume

D-231/D-232 add audited coverage and reject incomplete v2 runs; per-test findings still require proven attribution
and ancestry. Legacy v1 has unknown coverage.

M13.1, 2026-12-05. R-REP-03 uses the additive version-1 kinds `CHATTY_CALL`, `BOUNCE_BACK` and
`MEASURED_CALL_VOLUME`, with named string evidence including the reserved `test` and `call-site` keys (D-223).
Every recorded finding names its producing test. Input counts `recorded-files` and `recorded-tests` state what was
read; absent evidence leaves static findings intact and states the internal-only, executed-test coverage limit.
The incubating analysis options accept recorded inputs so the Maven goal is not their only consumer (D-214).

Chatty counts sum boundary-crossing rows for the same root ordinal, callee, contract and simple method, then take
the maximum. Compare strictly above a non-negative integer threshold, default ten; equality is not chatty and zero
is valid. Reject invalid configuration naming its key and value. Never add independent roots or borrow an unrelated
edge's maximum. Bounce-back findings use recorded paths crossing the boundary, never inferred row order. Both are
costs; volume is info, and no recording raises a blocker (R-REP-04).

Volume ranks static call-site groups by descending count within each test, with lexical tuple ties. Join on caller
and callee modules, contract and simple method name; overloads and multiple possible origins remain a group. Name
all origin members in `call-site`, separated by `; `, or `not visible to bytecode` when none matches. Do not claim
an individual site ran or multiply the count by its number of candidates. Use R-REP-02's lambda origins. Both
writers preserve the test, counts, chains, scope and attribution. Only absolute local paths are forbidden in report
values; normalized input names and identical evidence keep directory/jar output equivalent.

### D-229 — Recorded input failures reuse TL0083

Clarified by D-231/D-232: empty files are legacy v1 only. TL0083 still means unreadable/malformed input; TL0084
adds a distinct valid-but-incomplete recording failure, rather than reusing TL0083's meaning.

M13.1, 2026-12-05. Extend D-225's existing unreadable-input diagnostic TL0083 to recorded JSONL files; add no TL
constant or catalog entry. The constant already means failure, and the same actionable diagnostic can name an input
that could not be analysed. A malformed or unreadable recording always fails `topolith:report`, including under
`fail-on=none`, as M13 requires. This adds a recorded-input case to TL0083; D-225's class and
migration behavior stays unchanged. Catalog and diagnostics wording cover both conditions.

R-REP-03 defines schema validation, including duplicate tuples, root/count consistency and filename/test identity.
Unknown keys are ignored for additive compatibility and an empty recording is valid. List bad recording names as
`calls/<filename>` in `inputs.unreadable`, use D-225's bounded goal messages and retain TL0082 for simultaneous
static blockers under `blocker`. A new TL0084 would duplicate the same unreadable-input action without helping the
user fix the file. AC-REP-27 belongs to M13.3; no catalog count changes in M13.1.

### D-230 — Complete capture with explicit attribution

M13.4, 2026-12-06; owner accepted RFC 0005 Amendment 1. Every enabled eligible module-call observation start is
captured in its owning context regardless of thread, including throwing calls. Each invocation has a unique opaque
identity; repeated public test names aggregate only within the run. Ownership comes from explicit invocation tokens,
recorder ancestors or a declared exclusive-context session, never active-test cardinality or timing. Conflicts fail
verification after persistence. Invocation identity does not prove ancestry. Immutable recorder continuations retain
roots and callback chains after the production observation stops without reopening it; missing claimed parents are
audited. D-226's internal-only, loopback/external/none exclusions remain and tracing cannot change evidence.

An exclusive session permanently binds a fresh context to one invocation, rejects reuse/second owners, retains late
ownership and labels attribution `exclusive-context`, not causal. Tests isolate external inputs; context ownership
cannot invent parents. R-TEST-07 specifies invocation and root isolation; AC-TEST-44/45 (M13.5) and AC-TEST-46 (M13.8)
prove these boundaries. Rejected: singleton-active-test fallback, tracing linkage, HTTP-only capture, documentation
alone and context ownership as the sole mechanism.

### D-231 — Recorded file v2 and disjoint audit

M13.4, 2026-12-06; owner. Amends D-227. R-TEST-07 defines UTF-8 JSONL under a fresh run directory: mandatory v2
header with run/class identity, sorted typed call rows with the v1 tuple/root vocabulary, one final audit object.
Zero-call classes still publish header/audit. The coordinator's manifest lists the exact class files, participant
completion and per-context policy/capabilities. Known-class starts, including late ones, live in class audits; all
other starts live only in context audits. Totals reconcile without charging unknown work to an arbitrary test or
double counting context/class starts. Audit reasons retain tuples and original public names when known, never
transport tokens, payloads, authentication values, trace ids or timestamps. An owned start missing claimed ancestry
is audit-only; it cannot supply a made-up root or bounce-back chain.

The header makes old strict readers fail visibly. New readers may explicitly select legacy flat v1 input
(`topolith.report.recorded-format=v1` in Maven), labelled coverage `unknown`, never merge it into verified v2. A
requested v2 run must have the matching finalized manifest;
files from another run, deleted/renamed/unselected tests or recording-off leftovers cannot be current evidence.
Report JSON/Markdown add equivalent coverage, audit, policy and capability fields; `report-version` stays 1 (D-223).
This coverage describes the enabled eligible recording window, not the entire application.

### D-232 — TL0084 means declared recording coverage is unavailable

M13.4, 2026-12-06; owner. Register TL0084 as a single `failure` severity (INV-10). It covers missing required
recording infrastructure, invalid configuration/token, conflicting owners, unclassified unattributed starts,
missing claimed ancestry, outstanding tracked work at the deadline and incomplete/foreign/missing run evidence.
Persist audit diagnostics before failing test verification, never throw that verification failure into a business
call. Report ingestion fails under both `fail-on=none` and `blocker`. TL0083 remains unreadable/malformed evidence
(D-229); a well-formed but incomplete recording is a different diagnostic.

Partition eligible starts into attributed, unattributed, late and positively identified fixture activity; autonomous
is a subset of unattributed. Identified startup/class fixtures and autonomous scheduler ticks/broker deliveries with
no test correlation are counted without failure. Known late starts remain with the original invocation, are excluded
from findings and alone do not fail. Any of these still fails if it exposes conflicting/invalid ownership, missing
claimed ancestry or unfinished tracked work. Zero active tests proves no exemption; an unknown common-pool start is
an attribution gap. R-TEST-07 defines exact counters/reasons. M13.5 adds the `TopolithCode` constant/catalog-count
assertion with AC-TEST-47; M13.9 proves report rejection with AC-REP-33.

### D-233 — Class, launcher and coordinator finalization with a bounded deadline

M13.4, 2026-12-06; owner. The Spring listener scopes setup/execution/teardown and verifies in `afterTestClass`.
A JUnit Platform launcher-session integration starts before participating tests, retains enough closed-invocation
ownership for late diagnostics and verifies/completes each test-JVM participant at session close. The coordinator
seals registration only after all test JVMs exit and all class/participant checks complete, then atomically publishes
the final manifest. Missing integration/completion, crashes (including ignored process failures), failed verification
or interruption cannot yield successful partial evidence. No participants is missing infrastructure, not zero-call
coverage. In non-Maven execution the launcher coordinator supplies the launcher-session final boundary, without
Maven's independent execution inventory (D-234). Ingestion validates completion but never replaces test-time
verification.

The tracked-work deadline defaults to five seconds. `topolith.test.record-calls.verification-timeout-ms` is a positive
integer, default `5000`; invalid values fail setup with TL0084. Timeout persists outstanding counts and fails; a longer
bound cannot bless unfinished evidence. Recording covers only through finalization; tests join work required for
their assertions within that window. Late starts remain audit-only. Release recorder state and detach integrations
at the session boundary. Publish failed tests too. Atomic replacement, coordinated class writers and temporary-file
cleanup/scavenging prevent partial current evidence; never scavenge a live owner's write. AC-TEST-38/39/49/51 (M13.5).

### D-234 — Maven generates and coordinates the run; other launchers may generate it

M13.4, 2026-12-06; owner amended the proposed explicit-build-input recommendation. An adopter never supplies a
Maven run id. The per-project `topolith:prepare-recording` goal at `initialize` generates a fresh opaque id, creates a
create-new claim under `runs/<id>/` and sets project properties `topolith.test.record-calls.run-id` and
`topolith.test.record-calls.directory`. Reject Maven run-id overrides; the normalized absolute root defaults to
`${project.build.directory}/topolith/calls`; explicit Maven directory overrides must be absolute or fail TL0084.
This avoids Surefire/Failsafe user-property precedence reintroducing a relative location. Project
properties isolate reactor projects. Surefire/Failsafe explicitly reference these properties in
`systemPropertyVariables`; RFC 0005 Amendment 1 gives the exact fixed plugin configuration. With that wiring,
`topolith.test.record-calls=true` remains the only adopter setting. The report reads those same project properties,
so test working directories and custom build directories cannot split the writer and reader.

`topolith:finalize-recording` at `verify` performs coordinator sealing after tests; a `test`-only invocation must run
it explicitly before the report. Both goals are M13.5 (AC-TEST-50/51), together with core session ownership. Duplicate
prepare in the same project/session reuses its claim; duplicate finalize returns the same result/counts. A new Maven
session generates a new id. The coordinator alone registers participants and owns the claim; foreign/reused ids fail,
crashed participants never finalize, and off leaves all files untouched. The report selects only a named run's exact
manifest list; it never guesses the newest directory or treats a missing requested run as absent evidence.

Finalization never trusts self-registration as the expected inventory. Independently read the test classes actually
run by this build's recording Surefire/Failsafe executions from their own `TEST-*.xml` files in their configured
reports directories. Use current-execution reports only, never stale reports. An unavailable reports directory,
unreadable reports/results or unprovable current-build ownership fails TL0084. Seal `complete` only if every inventory
class has a verified v2 class file of this run, every registered participant completed and the executions' results
show no fork crash/timeout, including ignored failures. Missing/extra class files, incomplete participants and fork
crashes/timeouts leave the manifest `failed`; fork B never registering cannot hide behind fork A's completion.
The manifest records `coverage-scope: "maven-executions"` and sorted `expected-classes` independently of participant
registration; R-TEST-07 defines the exact reconciliation and AC-TEST-51 (M13.5) tests the never-registered fork.

Explicit run-id and directory properties remain for non-Maven/IDE launchers. If no id is supplied their coordinator
generates one per launcher session, creates the claim before execution and announces its id/location; the directory
default is `target/topolith/calls` relative to that launcher's JVM working directory. Sharing JVMs requires one
coordinator's id/absolute directory. A later standalone report explicitly names both properties without preparing a
new run. These launchers have no independent inventory: the manifest records `coverage-scope: "launcher-session"`
and `expected-classes: null`. Markdown and JSON label completed coverage as verified for that launcher session's
participating tests only, without Maven execution-inventory reconciliation. Complete older runs remain until explicit
cleanup; interrupted runs remain diagnostic, never verified.

### D-235 — Recorder-only execution-boundary adapters

M13.4, 2026-12-06; owner. Use a private Micrometer context registry/snapshot factory containing only recorder
identity and immutable ancestry; depend directly on `io.micrometer:context-propagation` if required by the adapters.
Never capture global accessors, transaction/security/tenant/MDC state or enable global automatic propagation.
All adapters activate only with recording; optional servlet/reactive/Boot-client/broker integrations have class
checks and report capability metadata. Missing/no-op observations or required infrastructure fails TL0084; a missing
unused optional integration does not. Host observation predicates still define which starts can be seen. No adapter
may instantiate dormant module implementations or create scheduler/listener infrastructure (INV-2, INV-7).

HTTP captures tokens per request for managed TestRestTemplate/WebTestClient/MockMvc and an explicit unmanaged-client
adapter. `X-Topolith-Test-Recording` is context-bound, short-lived and, subject to D-236, test-host-only, consumed
before application handling, cleared on all dispatch completion paths, and stripped/never forwarded by Topolith
outbound clients.
It conveys identity, not parentage. Executor decoration captures at submission, composes existing decorators and
covers the executor selected by `@Async`; private executors/CompletableFuture use explicit adapters/wrappers.
In-process asynchronous/after-commit listeners preserve delivery/rollback/transactions; brokers need test correlation
or a consumer scope. Autonomous schedules never inherit the test active at registration. WebFlux uses Reactor Context
across subscription/scheduler hops, restoring only recorder state and cleaning completion/error/cancellation.
Results, exceptions, transaction suspension and production observation parents match recording off (INV-6).
AC-TEST-40 (M13.6), AC-TEST-41/42 (M13.7) and AC-TEST-43/48 (M13.8) prove these boundaries.

### D-236 — Opt-in HTTP recording redirect guard

M13.6, 2026-12-06; owner. Each recording HTTP client may opt into a redirect guard that drops the recording header
when a hop leaves the test host (scheme, host and port). Apache HttpClient 5 and Reactor Netty use their native
execution/redirect hooks, retaining the adopter's client, TLS, timeouts and redirect policy; no transport is rebuilt
from scratch. Both integrations are class-presence guarded. JDK and Simple transports retain their settings and
follow only when the original client would; Simple never follows a change of scheme. The global
`topolith.test.record-calls.redirect-guard` property enables it for all clients; it defaults to `false`, and an invalid
value fails setup with TL0084. Without the guard the adopter's transport is unchanged and may forward the header on
redirects; warn per context naming unguarded recording clients and how to opt in, repeating only as new clients
appear. HTTPS and unsupported transports (including Jetty and custom factories/connectors) keep working unchanged,
skip the guard and are named in the WARN, never TL0084. Log no warning when all recording clients are guarded.
Mock-bound clients, including MockMvc, are exempt. Topolith's own outbound clients
always strip the header.

### D-237 — Request-scoped Reactor recorder restoration

The test WebFlux filter marks a request's Reactor Context with a snapshot from the recorder's private registry.
The filter restores that snapshot around deferred chain assembly and subscription. While installed, a keyed
`Hooks.onEachOperator` hook lifts every non-scalar operator with `Operators.liftPublisher`, preserving specialized
publisher shapes. Scalar/Callable sources are always returned unchanged. Gating happens at subscription: without a
recorder key in the subscriber Context, the lift returns the subscriber unchanged, with no per-signal cost. Otherwise
it installs a subscriber that restores recorder state in bounded scopes around subscription, signals, demand,
cancellation and fused polling. This includes preassembled sources and futures completed on unrelated threads.
A keyed scheduler hook captures recorder-private snapshots at scheduling while such a scope is active and restores
them during task execution, including subsequent scheduler hops; an unmarked task is returned unchanged.
Signal scopes retain active state for the same invocation so newer scheduler-captured ancestry is preserved.
Both hooks are reference-counted across cached application contexts and removed when the last filter closes,
including failed refresh; repeated close is harmless and other hooks remain installed. Unmarked publishers retain
scalar/Callable contracts, specialized types, fusion and Scannable metadata.
HTTP tokens still carry no parent (D-236).

Rationale: the filter boundary covers deferred subscription, lifted subscribers restore ownership before foreign
source signals schedule work, and scheduled task scopes carry it across hops. Assembly gating was insufficient:
a cached or preassembled async source can signal application callbacks before any request-assembled subscriber
restores ownership. Subscription-time gating covers each marked subscriber independently, including shared cached
sources. The unconditional scalar/Callable exclusion preserves blocking scalar contracts even on nonblocking
threads. Each scope closes immediately after execution.
Only recorder identity and immutable ancestry are captured; production observation scopes and host ThreadLocals are
not captured. The mechanism never enables Reactor automatic context propagation or adds a global Micrometer accessor.
Source: M13.8 slice brief, 2026-12-06. AC-TEST-43, D-235, INV-6.

### D-238 — Permanent exclusive ownership on the activity helper

`@Incubating TopolithRecordingActivities.exclusiveContext(context)` binds an enabled recorder context to its first,
currently executing test invocation. Call it before releasing isolated test inputs. Recording off is a no-op.
The recorder counts invocation starts across launcher sessions: a previously used context, a finished invocation,
repeated binding, a second invocation or a later launcher session cannot acquire that context (TL0084).
Independent contexts bind independently; callers isolate their external inputs. This extends the existing explicit
activity helper rather than adding a public session type with a misleading close or rebinding lifecycle.

The permanent owner also covers opaque HTTP, executor/common-pool, scheduled, listener and reactive starts and
tracked submissions in that context. Late work retains that owner. Invalid tokens, conflicting sources and loopback
exclusions keep their existing behavior. Ownership supplies no missing module parent: only observed host entries
can establish new roots; opaque module descendants remain audit-only linkage gaps. Captured ancestry still works.
Each context advertises `exclusive-context` policy and capability after binding. Class audits aggregate context
policies as `exclusive-context`, `causal` or `mixed`; manifest contexts retain their individual policy.
Source: M13.8 slice brief, 2026-12-06. AC-TEST-46, D-230, D-235, INV-2, INV-6.

### D-239 — Always emit recording coverage (M13 gate, owner)

JSON and Markdown extraction reports always include the defined `recording` representation, including static reports
with `coverage: "not-requested"`. Without selection, format version, run id and audit are null, scope/status/policy
are unknown and contexts are empty; Markdown renders nulls as unknown. This is additive within `report-version: 1`.
Source: M13 gate group A owner decision, 2026-12-07. R-REP-01, R-REP-03, AC-REP-34.

### D-240 — Incomplete inventory is unavailable coverage (M13 gate, owner)

Missing or extra expected-class inventory members in otherwise well-formed evidence fail report ingestion with
TL0084 and the fix to rerun the recording, including with foreign/open class evidence or unresolved audit gaps.
Malformed structures and impossible counter reconciliation remain TL0083, including duplicate participant ids,
competing class-file claims and class-owned attributed/late starts in context audits. An inventory mismatch does
not hide malformed evidence. Both fail-on settings preserve this split; ingestion does not replace test-time
verification (D-233).
Source: M13 gate group A owner decision, 2026-12-07. R-REP-03, AC-REP-33, D-231, D-232.

### D-241 — Topology source placement and default properties (M14.1, owner)

Insert the generated topology source directly above `defaultProperties`, below every other source; Boot's
`DefaultPropertiesPropertySource.moveToEnd` keeps defaults last. `SpringApplication.setDefaultProperties` values
count as packaged configuration: a generated-key disagreement fails startup with TL0090 naming both values and
origins, while equal values are allowed. `applicationInfo` carries no `topolith.*` keys and is irrelevant.
This resolves the failed lowest-precedence claim of RFC 0005 spike 3 and amends D-217's source placement.
Source: owner decision, 2026-12-07. R-TOPO-04, AC-TOPO-12 through AC-TOPO-14.

### D-242 — Packaged origins and conflict comparison

Exclude the generated source itself by identity and handle `defaultProperties` as packaged (D-241). For ConfigData's
`OriginTrackedMapPropertySource`, obtain `PropertySourceOrigin.get(source, key)`, unwrap the underlying origin to
`TextResourceOrigin`, then unwrap `OriginTrackedResource` to its underlying resource. `ClassPathResource` means
packaged, including active profile files and class-path imports; filesystem resources mean outside, including
imports and explicit locations. Command line, system properties, environment variables and test property sources
are outside. Keep the source identity and available file/line or source information in reported origins.

Check every loaded packaged value for each generated key, even when an outside value wins, so Boot ordering
cannot conceal an artifact's disagreement (INV-4). Compare resolved values with the property's existing semantics,
including R-MODE-01's mode normalization; equal resolved placeholders are allowed. The spike established the
resource discriminator; checking all packaged values follows D-217's no-conflicting-packaged-value rule.
Source: M14.1, 2026-12-07. R-TOPO-04, R-VAL-05, AC-TOPO-13 through AC-TOPO-15, AC-VAL-19.

### D-243 — Topology diagnostic groups

Reserve failure codes TL0085 through TL0089 for build checks, TL0090 for the startup packaged conflict and
TL0091 for a foreign or ambiguous generated resource (D-247).
TL0085 groups invalid/unreadable file and selection errors: fix the topology input. TL0086 requires listing a known
module's mode. TL0087 requires correcting a listed id or supplying its required descriptor/artifact, grouping the
runtime TL0016/TL0002 conditions. TL0088 requires correcting a service target's identity or internal exposure.
TL0089 requires enabling a required module or removing the dependency. TL0090 requires reconciling packaged and
generated settings. These codes name distinct repairs; parser variants share TL0085 rather than one code per key.
Runtime TL0001, TL0016 and TL0002 keep their existing meanings for hosts without generated topology (INV-10).
Source: M14.1, 2026-12-07. R-TOPO-03, R-TOPO-04, R-CAT-01.

### D-244 — Topology schema and generated metadata

Version 1 accepts root `version`/`deployables`, deployable `modules`/`service-id`/`url`/`port`, and module
`mode`/boolean `expose`/`service`/`remote`; a remote contains only `url` or `service-id`. Mode-string shorthand
matches the RFC example, boolean exposure flattens to `expose.enabled`, and competing location forms are invalid.
Duplicate mapping keys fail, including deployable and module ids. YAML merge keys fail at any depth. A missing selected
deployable is invalid input.
Other runtime knobs stay in host configuration as D-215 requires. Deployable port is serving metadata, never an
implicit `server.port` setting.

The goal writes directly beneath `${project.build.outputDirectory}` (location amended by D-245).
`topolith.topology.deployable` identifies the selection and `topolith.topology.sha256` is lowercase SHA-256 over the
input bytes. Identical input produces identical resource bytes without timestamps. Metadata is outside the module
namespace; a `none` module emits only mode (INV-2). These choices make generated artifacts inspectable and repeatable
without changing D-170's existing recorded-topology boundary.
Source: M14.1, 2026-12-07. R-TOPO-01 through R-TOPO-03, AC-TOPO-01 through AC-TOPO-07.

### D-245 — Topology generation after compilation

One `topolith:generate` goal binds to `process-classes`, replacing the earlier `generate-resources` phase because
the annotation processor produces host-defined module descriptors during `compile`. All file-only and class-path
checks run before writing, using the host's output directory plus its runtime dependency class path. This supports
modules declared in the host itself as well as modules supplied by dependency artifacts.
The goal writes `META-INF/topolith/topology.properties` directly into `${project.build.outputDirectory}`; no
generated-resources directory or Maven resource registration is needed. Packaging, tests and later AOT processing
consume the same output. The default topology file is `topology.yml` beneath the Maven session's top-level project
basedir (`session.getTopLevelProject().getBasedir()`), with `topolith.topology.file` overriding it.
Source: M14.3, 2026-12-07; owner. R-TOPO-02, R-TOPO-03, AC-TOPO-06.

### D-246 — Extraction target placement

`topolith:report -Dtopolith.target=<deployable>` reads the same topology model and file location as generation
(D-245), including the `topolith.topology.file` override. For findings that depend on the moved module's process
boundary, peers that run `internal` in the target are co-located. All other peers are across the boundary. The target
must run the moved module `internal` (TL0088). An unknown target uses the shared TL0085 diagnostic. There is no
exposure requirement for selecting a report target. Without a target both reports are byte-identical.
D-250 specifies the tooling API for selecting a target. `report-version` stays 1 (D-223).
Source: M14.5, 2026-12-07; owner. R-REP-01, AC-TOPO-19.

### D-247 — Generated topology ownership

Enumerate every `META-INF/topolith/topology.properties` with the application's class loader. A copy is host-owned
when it is under the main application class's code source or in an exploded class-path directory reached by a
`file:` URL. When Boot loads the main class from `BOOT-INF/classes/` or `WEB-INF/classes/`, the outer root of that
same executable archive is also host-owned. Compare the containing archive for `jar:nested:` and `jar:file:`
URLs using decoded file paths. Repackaging keeps the generated `META-INF` entry at that root. Any
copy in a different archive, including a nested dependency jar, is foreign. An exploded copy can live in a
different root from the main class, including Maven's `target/classes` when the test main class is in
`target/test-classes` and IDE layouts with separate class and resource roots.

Use exactly one host-owned copy when there are no foreign copies. Any foreign copy or multiple host-owned copies
fail with TL0091 naming every origin. Zero copies retain the no-generation path, including TL0001 for a missing
mode. With no main application class, an exploded directory still qualifies and a sole jar copy is also accepted.
In a native image, a sole embedded `resource:` copy qualifies because AOT validates ownership at build time.
Multiple copies still fail with TL0091, and TL0063 checks the recorded settings for runtime drift.
A source already in the environment is reused only when its recorded resource matches the selected URL after these
checks. In an exploded multi-module IDE or reactor run, a sibling module's `target/classes` copy counts as
host-owned. Packaged runs reject a sibling's jar copy.
Source: M14 gate, 2026-12-07; owner. R-TOPO-04, AC-TOPO-12, AC-TOPO-16.

### D-248 — Packaged conflict validation timing

Install the generated source during every environment post-processing invocation at the position specified by
D-241. Spring Cloud's nested bootstrap context can inherit defaults before the main application's ConfigData is
available. Use the environment created by Spring Cloud's bootstrap listener to identify that context. A property
source named `bootstrap` in the main environment does not defer TL0090. Check the main environment after
ConfigData and repeat the check before resolving the running topology or recording it for AOT so late property
sources participate.

Compare resolved values when both resolve, using D-242's normalization. When both values contain unresolved
placeholders, compare their text after any partial resolution. When only one side is unresolved, defer the
comparison until both resolve. Also defer if a resolver throws without returning partially resolved text, as it
does for a circular placeholder. A resolved disagreement in a packaged source still fails even if an outside source
overrides the key. Equal values also pass when Spring Cloud refresh reprocesses ConfigData.
Source: M14 gate, 2026-12-07; owner. R-TOPO-04, AC-TOPO-13, AC-TOPO-14, AC-TOPO-15.

### D-249 — Referenced discovery groups

When `service:` resolves through discovery, every listed deployable sharing the resolved `service-id` must run
each referenced module as `internal` with `expose: true`. This covers explicit ids and ids defaulted to the names
of deployables without a URL. A failure is TL0088 and names the reference, shared id and every deployable lacking
the required module, mode or exposure. A load balancer can route to any member of the discovery group.

A `service:` reference that resolves to a URL checks the target alone. A deployable with a URL joins a discovery
group only when it declares an explicit `service-id`. Group validation applies only to ids reached through a
symbolic `service:` reference. Managing registry members outside the topology file remains a deployment concern.
Source: M14 gate, 2026-12-07; owner. R-TOPO-01, R-TOPO-03, AC-TOPO-02, AC-TOPO-05.

### D-250 — Separate report target value

D-250 amends D-246's tooling API. The four M13 components of `ExtractionReport.Options` remain
`recordedCalls`, `chattyThreshold`, `recordingRoot` and `runId`. `ExtractionReport.withTarget(file, deployable)`
creates an immutable `@Incubating` `ExtractionReport.Target`. The additive overload
`ExtractionReport.analyze(classPath, moduleId, options, target)` accepts the target alongside the options.
The existing overload uses host placement and preserves both report renderings byte for byte.

When target selection fails with TL0085 or TL0088, Maven fails and writes both reports with a path-free
diagnostic and empty findings. The diagnostic omits target values that are not plain deployable names (R-REP-03).
Recording scope and status come only from a version 2 manifest with the requested run ID. `report-version` stays 1.
Source: M14 gate, 2026-12-07; owner. R-REP-01, R-REP-03, AC-TOPO-19.

### D-251 — Selected deployable and shared Service selector

Opt-in generation writes a Service and values fragment only for the selected deployable when it exposes an internal
module. A selection serving no modules loses any stale pair. The Service name is the resolved service id even for
a deployable with a URL. A unique id selects pods by deployable name. Serving deployables sharing a resolved id
emit an identical Service and the adopter labels their pods with `app.kubernetes.io/name: <service-id>`.
With the option on, every member of the selected deployable's shared id group must have the same resolved port
(explicit or 8080); other groups are not checked (D-253). Mismatches fail with TL0092 naming the id and every member
and port.
Source: M15.1, 2026-12-07; owner. R-TOPO-05, AC-TOPO-22, AC-TOPO-23, AC-TOPO-25, D-218, D-249.

### D-252 — Invalid Kubernetes names fail generation

Opt-in generation fails with TL0092 if the selected deployable name fails Kubernetes label-value validation, even
for a shared id or a deployable serving no modules. An emitted Service name must pass DNS-1035 and its selector
must pass label-value validation. The diagnostic names the selected deployable, offending value and violated rule.
Only the selected deployable's own name, id and group are checked (D-253).
Source: M15.1, 2026-12-07; owner. R-TOPO-05, AC-TOPO-25, INV-10.

### D-253 — Kubernetes checks cover the selection only

TL0092's mismatched-port rule covers only the selected deployable's service-id group, never another group in the file,
so an unrelated or non-serving deployable no longer fails on another team's ports (confirms D-252's port rule).
The goal deletes the selected deployable's `<name>-service.yaml` and `<name>-values.yaml` before it reads the topology
file, whatever `<kubernetes>` is set to, as it does the stale `topology.properties`; a failure or turning the option
off leaves no stale pair. It skips the delete when the name fails the label-value rule (D-252), since no file can
exist under such a name and it rules out path separators and `..`.
Source: M15 gate, 2026-12-07; owner. R-TOPO-05, AC-TOPO-25, D-251, D-252.

### D-265 — Reserved prefixes in module configuration

TL0093 rejects keys under the reserved top-level prefixes `spring`, `server`, `management`, `logging`, `debug`,
`trace` and `topolith` regardless of the module id. These prefixes are valid module ids. A module named `server`
still gets TL0093 for `server.port` in its module configuration file (R-CONF-01).

### D-266 — Late mode changes for modules that ship configuration

Activation resolves modes at context refresh. Compare that mode with the one at file selection only for modules
that ship at least one `config/modules/<id>*` resource in their descriptor root. A base file or any profile variant
in `.yml` or `.properties` qualifies. A mismatch fails with TL0095, naming the module and both modes (R-CONF-01).
This includes a mode absent at selection and supplied later by an initializer or `@DynamicPropertySource`.
Modules without these resources use the mode resolved at context refresh, including late overrides.

### D-267 — Longest module id wins in a shared root

When several modules share a descriptor root, a resource `config/modules/<name>[-<profile>].{yml,properties}` whose
name equals another module id in that root, or starts with `<other-id>-` for a longer other id, belongs to that
longer-id module only. It is never a profile variant of the shorter id: with `order` and `order-history` in one root,
`order-history.yml` and `order-history-dev.yml` belong to `order-history`, and `order` cannot have a `history`
profile variant there. Selection, loading, the AOT inventory and its resource hints all apply this rule, so a `none`
module's files never reach a shorter-id module (INV-2) or count as that module's resources for TL0095 (R-CONF-01).
No new TL code.

### D-268 — Configuration checks at AOT startup

JVM AOT startup rechecks TL0094 only in the current class-path roots of modules recorded at build time (D-186).
Unrecorded modules are outside the AOT topology and are not checked. Native images check descriptor roots during
AOT processing, when the original classpath is available.
Native resource URLs omit the original descriptor roots. TL0094 names the smallest module id when a root has
multiple owners. TL0093 validates each loaded resource during AOT processing and startup, including resources
selected from the recorded inventory on native startup (R-CONF-01).

The AOT inventory manifest lives at `META-INF/native-image/io.github.rey5137/topolith/aot-module-configuration`
so the environment post-processor finds it even on Spring Boot's test AOT classpath. The Maven test AOT goal
copies only generated resources under `META-INF/native-image/**` to that classpath (R-AOT-02).

### D-269 — Host root exemptions for TL0094

TL0094 exempts the known code-source root of `SpringApplication.getMainApplicationClass()` and the roots of
class-valued sources from `SpringApplication.getAllSources()`, including during JVM AOT startup. That set combines
primary sources and sources supplied via `setSources`. A class source qualifies if its type hierarchy carries
`@SpringBootConfiguration` directly or through a meta-annotation. A host can keep its Boot application
configuration in these roots when it also declares a module. Boot tests can set the main class to the test class
and supply the application's configuration as a source. `@SpringBootTest(classes = ModuleStandaloneApp.class)`
exempts that module JAR's root. If none of these classes identifies a root, check all eligible module roots
(R-CONF-01).

### D-270 — Module configuration roots and misplaced files

A module's configuration root is its descriptor root. A descriptor in the outer root of the main class's Boot
executable JAR or WAR maps to its `BOOT-INF/classes/` or `WEB-INF/classes/` code-source root, using R-TOPO-04's
archive origin check. An owned candidate wins and foreign copies are ignored. When a known module's configuration
exists only outside its owned root, startup fails with TL0096 in every mode. This includes split class and resource
roots. A file owned by another module in its own root does not count as misplaced. This reverses AC-CONF-01's
earlier treatment of a foreign-only file. Native-image support for split roots remains open.

Source: owner decision, 2026-12-08. R-CONF-01, AC-CONF-01, AC-CONF-02, AC-CONF-07, R-TOPO-04, AC-TOPO-16.

### D-271 — Boot module configuration filenames and default profiles

Recognize base and profile variants in `.properties`, `.yml` and `.yaml`, in descending precedence within the
same base or profile. When no profile is active, select variants using `environment.getDefaultProfiles()`.
Owned `.yaml` files count towards TL0095 presence, the AOT candidate inventory and native resource hints and
digests. A newly selected `.yaml` variant can trigger TL0063 on JVM AOT or native startup.

Source: owner decision, 2026-12-08. R-CONF-01, AC-CONF-01, AC-CONF-07, AC-CONF-08, AC-CONF-11, R-AOT-02.

### D-272 — Module configuration without environment preparation

An `internal` or `loopback` module that ships a module configuration resource fails with TL0095 and selection mode
`<not selected>` if no module configuration selection ran. Take resource presence from the recorded AOT snapshot
when available and otherwise from the configuration candidates of the descriptors discovered for activation.
`TopolithTestModes.applyTo(ApplicationContextRunner)` and
`TopolithPlacementTest.withPlacement(WebApplicationContextRunner)` load module configuration through a context
initializer that uses the internal Spring Boot bridge.

Source: owner decision, 2026-12-08. R-CONF-01, AC-CONF-11, R-TEST-01, R-TEST-05.

### D-273 — Module ids and relaxed property binding

Reject distinct module ids that become equal after removing dashes, such as `ab` and `a-b`, during descriptor
identity validation. TL0006 names the colliding ids. Spring Boot relaxed binding treats their `<id>.` property
prefixes as equal, so accepting both would let host module order silently pick a winner (INV-4).

Source: owner decision, 2026-12-08. R-DESC-04, AC-DESC-08.

### D-274 — Adopt history script dialect

The adopt history script (R-ADOPT-02, step 5) is generated per SQL dialect. The dialect comes from the one JDBC
driver in the effective POM (H2, PostgreSQL, MySQL or MariaDB, SQL Server, Oracle) and `-Dtopolith.adopt.dialect=<name>`
overrides it. With no driver, an unknown one or several, step 5 stays `TODO` and its finding names the override. The
script writes identifiers in the dialect's form, creates the module's tracking table with Flyway's column shape for that
dialect and fills it with `INSERT ... SELECT` from the old table. It assumes the module table does not exist: a rerun
fails loudly on it, and the report says so.

Rationale: spike 3 proved the copy on H2 only; one portable `CREATE TABLE ... AS SELECT` would lose Flyway's key and
column types elsewhere, and a script that silently skips an existing table hides a half-applied adoption (INV-4).

Source: owner, 2026-12-09. R-ADOPT-02, RFC 0006 spike 3, AC-ADOPT-18, AC-ADOPT-19.

### D-275 — Adopt history file written on every run

Every run, not only `apply`, writes `target/topolith/adopt/<id>-history.sql` whenever the module has migration scripts
under `db/modules/<id>`. The script is deterministic from the scripts and the configuration. `apply` only moves scripts
and writes `package-info.java`; nothing is added to the source tree.

Source: owner, 2026-12-09. R-ADOPT-03.

### D-276 — Adopt apply acts only on `TODO` steps

`apply` acts only on steps that are `TODO` and checks targets only for those. A `DONE` step is skipped, so a second run
is a no-op. TL0098 applies to an existing target of a `TODO` step.

Source: owner, 2026-12-09. R-ADOPT-03, AC-ADOPT-14.

### D-277 — Adopt diagnostics scope and Q-36

TL0097 covers an absent module and an absent or ambiguous contract package (one code, RFC 0006 new ids). Step 3 also
names the files of a configured `spring.config.name`, read from the application's own `application.*` files and POM, never
from the runner's environment. This answers Q-36 for the adopt checklist; TL0094 itself is unchanged.

Source: owner, 2026-12-09. R-ADOPT-02, Q-36.

### D-278 — Adopt apply skips a step that would need judgment

When a `TODO` step's change needs judgment, `apply` skips that change, leaves the step `TODO` with a finding naming
the reason, and still writes the reports and makes the other steps' changes. Step 5 skips a move that would require
editing a Liquibase `include` or `includeAll`, naming the changelog and the include. Step 2 writes only in the
selected project whose compile source root contains the root package. With no such source root, it names the package
and tells the user to run the goal on the owning project. TL0098 still applies only to an existing apply target.

Source: owner, 2026-12-10. R-ADOPT-03, AC-ADOPT-21.

### D-279 — Adopt apply moves referenced migrations

Step 5 moves only migration files referenced by a configured location or changelog. A Liquibase changelog at the
classpath root leaves unrelated resources in place. A relative `sqlFile` moves with its changelog when the reference
still resolves. A `sqlFile` move that needs a reference edit leaves step 5 `TODO` with a finding. A placeholder in
a relative `sqlFile` path leaves the changelog and payload in place, and the finding names the placeholder.

When the source resource root's Maven output prefix excludes the destination, apply uses a unique alternative root
that can supply the target path. With zero or multiple alternatives, step 5 stays `TODO` with a finding naming the
target. With two alternatives, a target file in one of them still leaves step 5 skipped. Both kinds of skip follow
D-278, so the descriptor step and reports still run.

Source: owner, 2026-12-10. R-ADOPT-03, AC-ADOPT-13, AC-ADOPT-21.

### D-280 — Adopt migration location, history schema and report cleanup

A placeholder anywhere in a configured Flyway location or Liquibase changelog value leaves the whole value
unresolved. Step 5 stays `TODO` even if there are no scripts, names the value and skips the move. Descriptor apply
still runs when eligible. History SQL uses Flyway's default schema or first configured schema, and Liquibase's
Liquibase schema or default schema, in that order for each tool. It qualifies the old and module history tables.
Flyway schema precedence applies to the base configuration and to the base with each profile file applied.
A profile that changes the effective schema makes it ambiguous. The same effective schema across those
configurations can be used to generate history SQL.
An ambiguous schema leaves step 5 `TODO` with a finding. Unresolved locations and ambiguous history schemas
prevent history SQL generation. When a run writes the reports with no script to publish, it deletes the previous
history script, including on TL0097.
When Flyway scripts are already in the module migration directory and apply skips the Liquibase move, the script
contains only Flyway history SQL.

Source: owner, 2026-12-10. R-ADOPT-02, R-ADOPT-03, AC-ADOPT-10, AC-ADOPT-18, AC-ADOPT-20, AC-ADOPT-21.

### D-281 — One adopt execution per reactor

The last selected non-POM project in Maven reactor order analyzes and applies to the reactor and writes reports
under its own build directory. The other selected non-POM projects validate their goal inputs and compiled output,
then log a skip naming the owner. This prevents two projects from applying the same move against the same
compiled resources in a single goal invocation.

Source: owner, 2026-12-10. R-ADOPT-01, AC-ADOPT-03, AC-ADOPT-13, AC-ADOPT-14.

### D-282 — Data ownership on a served contract route

On a loopback or other test-served provider request, the data-ownership listener attributes server-thread statements
to the module of the matched Topolith-exposed contract provider. Resolve the route after stripping the context and
servlet paths as `RecordingServletFilter` does. A host handler under the same `/<id>/…` prefix receives no route
attribution. A current `topolith.module.call` observation takes precedence. D-284 adds the transaction opener before
the frame fallback. The rule is test-only and needs no server-side observation or runtime change.

Spike 2 found only `http.server.requests` current on the loopback server thread at commit. The frame fallback at
that point works only through CGLIB proxy frames.

Source: RFC 0006 spike 2 and owner, 2026-12-10. R-ARCH-08, AC-ARCH-42, AC-ARCH-50, AC-ARCH-59.

### D-283 — Conflicting table claims

If two modules claim the same canonical table on the same `DataSource` (D-288) through entity mappings or migration
DDL, the data-ownership check fails TL0102 naming both modules and their sources. This includes two migrations
using `CREATE TABLE IF NOT EXISTS`. A module claim takes precedence over host DDL. The host owns only tables
without a module claim.

Idempotent DDL can succeed for two conflicting claims, so successful migration does not establish a unique owner.

Source: owner, 2026-12-10. R-ARCH-08, AC-ARCH-54, TL0102.

### D-284 — Transaction opener attribution

Use the current `topolith.module.call` observation, then the served contract provider (D-282), then the current
Spring transaction's opener, then the innermost module frame. Resolve the opener by mapping the declaring or target
class in Spring's `@Transactional` transaction name to its module package. If none identifies a module, treat the
statement as the host's, skip the ownership check, and count and name it as unattributed in the test summary.

A JDK proxy can flush a transaction at commit after the module method's frame has unwound.

Source: owner, 2026-12-10. R-ARCH-08, AC-ARCH-50, AC-ARCH-55, AC-ARCH-56. Amends D-260 and D-282.

### D-285 — Explicit pruning of table baselines

Normal runs retain every frozen table pair and list unseen pairs as stale in the test summary. Remove stale pairs
only in a `warn` run with `topolith.test.data-ownership.prune=true` (D-287) or by hand. A removed pair cannot come
back (P-4).

A partial run may skip legitimate frozen accesses.

Source: owner, 2026-12-10. R-ARCH-03, AC-ARCH-52, AC-ARCH-57. Amends D-262.

### D-286 — Recorded shared-table severity

A recorded `SHARED_TABLE` finding is a `BLOCKER` unless the attributed module's `table` baseline freezes that
module and table pair, in which case it is a `COST`. `fail-on=blocker` fails on the unfrozen finding.

A frozen hit retains evidence of the extraction cost while respecting the existing exception.

Source: owner, 2026-12-10. R-REP-03, AC-REP-36. Amends D-263.

### D-287 — Explicit one-time table freeze

Only a `warn` run with `topolith.test.data-ownership.freeze=true` adds table pairs. The first freeze writes
`table-frozen` to the module's baseline. A repeat freeze fails TL0030 naming the baseline and marker.
The baseline parser and both writers accept the marker, and it survives pruning the last pair. Pruning with
`topolith.test.data-ownership.prune=true` works only under `warn`.

Keeping the marker after pruning prevents a later freeze from restoring a removed exception.

Source: owner, 2026-12-10. R-ARCH-03, R-ARCH-08, AC-ARCH-51 through AC-ARCH-53, AC-ARCH-60, AC-ARCH-61, TL0030.
Amends D-262 and D-285.

### D-288 — DataSource-scoped table identity

Identify a table by its `DataSource` bean name and resolved catalog, schema and table. Fold unquoted identifiers per
`DatabaseMetaData` and keep quoted identifiers literal. Include a catalog only when named in SQL or the mapping.
Claims and hits on different beans are independent. The listener resolves the default schema for each hit and
always records the bean name. D-294 specifies the required bean prefix and lossless resolved table name for
baseline entries.

Connection defaults can include a generated catalog name, and two beans can serve identically named tables.

Source: owner, 2026-12-10. R-ARCH-03, R-ARCH-08, R-REP-03, R-TEST-07, AC-ARCH-49, AC-ARCH-54, AC-ARCH-58,
AC-REP-38. Amends D-262, D-283 and D-286. Amended by D-294.

### D-289 — Data-ownership model placement

`topolith-core` resolves table identities and validates claims using JDK JDBC metadata. It also supplies the table
name rules and migration declaration reader shared by R-REP-02 and the test check. The Spring test integration
supplies the DataSource bean, managed entity mappings, and migration sources for each claim.

Source: M18.2 ownership-model placement. R-ARCH-08, R-REP-02, INV-7.

### D-290 — SQL during test context initialization

Build the ownership model once the singleton migration runners and entity managers are initialized. The test summary
counts and names intercepted SQL before that point as pre-activation SQL, including application initialization SQL.

Source: M18.2 review round 1. R-ARCH-08.

### D-291 — Unresolved migration table placeholders

Apply the selected runner's placeholder or changelog parameter settings when discovering migration tables.
If a migration table name still contains a placeholder, omit the claim and count and name it in the test summary
with its DataSource and migration source. Discovery reads only runners that have already been created, so it never
creates a runner or runs a migration. A runner it cannot read, such as a version without a field it inspects,
never fails startup: count and name it in the summary as an unreadable migration runner.

Source: M18.2 review round 2. R-ARCH-08.

### D-292 — Launcher-session boundary for freezing and pruning tables

A `warn` freeze or prune writes at JUnit Platform launcher-session close, using the cross-owner pairs seen by every
Spring context in that JVM. Each write flag applies only to resources loaded by a `warn` context with that flag.
Run freeze and prune in a single test JVM (`-DforkCount=1` with Maven). A second fork
attempting to freeze the same baseline fails TL0030 on the marker and leaves the file unchanged. Without a launcher
session, freeze and prune write nothing and log a warning.

Source: owner, M18.3 continuation. R-ARCH-03, AC-ARCH-51, AC-ARCH-52, AC-ARCH-61.

### D-293 — Baseline encoding for DataSource names and schema-less tables

Double-quote a DataSource bean name containing `:`, `.`, `"`, whitespace or `->`. Escape a quote inside the name
with `""`. Leave ordinary bean names unquoted. For example, `table orders -> "read:replica":public.orders`.
When neither catalog nor schema resolves, use the bare table name after the required bean prefix, as in
`table orders -> ordersDb:orders`. For an explicit catalog with no resolved schema, see D-294.

Source: owner, M18.3 review. R-ARCH-03, AC-ARCH-53, AC-REP-38. Amends D-288. Amended by D-294.

### D-294 — Exact identity for a frozen table pair

Freeze always writes `table <module> -> <bean>:<resolved table name>` with bean quoting per D-293.
A frozen pair names one DataSource bean and one resolved catalog, schema and table. With an explicit catalog
and no resolved schema, write `catalog..table`. The other forms are `catalog.schema.table`, `schema.table`
and `table`. Keep literal dots within quoted identifiers.

The test listener and the offline matcher require the same bean and resolved table identity in every context.
Spring and the offline reader reject a bean-less `table` line with TL0030 before applying any pair from that
baseline. Keep the `table-frozen` marker when correcting the line by hand.

Source: owner, 2026-12-11. R-ARCH-03, R-REP-03, AC-ARCH-53, AC-ARCH-58. Amends D-288, D-293 and AC-REP-38.

### D-295 — Pilot acceptance criteria and expected reports

R-ADOPT-04 owns the pilot criteria AC-ADOPT-22 through AC-ADOPT-24. In both reports, normalize only the input counts
`classes` and `resources` to `${count}` because they include dependency JARs. The committed fixtures carry the same
placeholders. Compare everything else byte for byte, including `module-id`, `api-package`, `migrations` and `unreadable`.

Source: owner, M19.1. R-ADOPT-04, AC-ADOPT-22 through AC-ADOPT-24. Extends D-264.

### D-296 — Adoption advice for Boot persistence bean names

When a step 4 persistence bean finding uses a name registered by Boot auto-configuration (R-ADOPT-02), setting
`defaultCandidate = false` still leaves a bean name collision in a host. Advise renaming the bean to the module id
followed by the capitalised name, for example `inventoryDataSource`, and injecting it by that qualifier. Keep the
current bean name in the evidence. A finding for another name retains the existing fix.

Source: owner, M19.1 review. R-ADOPT-02, AC-ADOPT-25.

### D-297 — Adopted inventory test and upgrade artifacts

The adopted inventory module publishes the shared HTTP contract test as its test JAR. The standalone runner and
monolith use that JAR to run the same assertions. The adopted sample uses the Maven group
`io.github.rey5137.samples.inventory` so both runners can keep the `inventory-service` artifact id in the reactor.

Keep the goal-generated `inventory-history.sql` at the adopted inventory reactor root, alongside its POM.
Regenerate it by running the goal in apply mode on a temporary copy of the original legacy service. The library
and runner JARs do not contain the upgrade script.

Source: M19.2. R-ADOPT-04, AC-ADOPT-23, AC-ADOPT-24.

### D-298 — Stage the 0.3.0 release documentation

Use `Next release: 0.3.0` on the roadmap until the owner tags the release. That section takes the place of the
0.3 row in "What comes after". Use `[0.3.0] - Unreleased` as the changelog heading and leave the top-level
Unreleased section empty. The owner dates the release at tag time, as in D-254.

Source: owner, M19.3. R-BUILD-05, R-BUILD-06.

### D-299 — Tag and publish 0.3.0 (M16–M19) to Maven Central

M19 is verified. The changelog dates 0.3.0 as 2026-12-11, the `[Unreleased]` comparison starts at `v0.3.0` and the
roadmap lists 0.3.0 under "Released". The owner asked for the `v0.3.0` tag that publishes it. Supersedes the staging
in D-298.

Source: owner, 2026-12-11. R-BUILD-06, AC-BUILD-34, AC-BUILD-35.

### D-300 — Publish releases automatically and wait for Central

The release profile sets `autoPublish` to `true`, `waitUntil` to `published` and `waitMaxTime` to 7200 seconds. The
release job's timeout exceeds that wait. A `v*` tag now publishes to Maven Central without a manual step in the
Central Portal, and the job fails unless Central reports the deployment published. Supersedes D-72's manual
publication. 0.2.0 and 0.3.0 passed validation but were never published, because the manual step was not part of the
release process. CI's dry run still skips the upload.

Alternatives: keep manual publication and document the Portal step (already missed twice).
Source: owner, 2026-12-11. R-BUILD-06, AC-BUILD-37, D-72.

### D-301 — The BOM imports the Modulith platform

`topolith-bom` imports `spring-modulith-bom` at `${spring-modulith.version}` in its own `dependencyManagement`, next to
Boot and Cloud. Extends D-68's platform list. The 0.3.0 BOM inherited the import from `topolith-parent`, and the
flatten plugin dropped it from the published POM, so an adopter adding `spring-modulith-starter-jdbc` for
`topolith-events` (D-197) got no version. The reactor build still saw the parent's import; only the sample hosts built
against the installed BOM failed.

Alternatives: document an explicit Modulith version for adopters (contradicts D-68's "import only the BOM").
Source: owner, 2026-12-12. AC-BUILD-02, D-68, D-197.

### D-302 — Tag and publish 0.3.1 to Maven Central

0.3.1 carries only D-301's BOM fix. The changelog dates it 2026-12-12, the `[Unreleased]` comparison starts at
`v0.3.1`, and the docs site's install snippets and released-version statements name 0.3.1 (AC-BUILD-36). The owner
asked for the `v0.3.1` tag that publishes it.

Source: owner, 2026-12-12. R-BUILD-06, AC-BUILD-36, D-301.

### D-303 — Publish only the required checksums; hold 0.3.1

The release profile sets the Central plugin's `checksums` to `required` (MD5 and SHA1), not its default `all`. Central
counts every file, signatures and checksums included, against an organization's monthly file limit. With `all`, each
release uploaded about 335 files, and the `v0.3.1` deployment failed at publishing on that limit after three releases
earlier in December 2026. `required` cuts a release to about 201 files; `check_release_bundle.py` already accepts a
bundle without SHA256 and SHA512.

0.3.1 is not published, so the changelog moves its fix back under `[Unreleased]` and the docs site names 0.3.0 again
(AC-BUILD-36). It is re-tagged and published once Central accepts it: a raised limit, or the monthly reset on
2027-01-01. Supersedes D-302's dated 0.3.1 entry.

Alternatives: cut 0.3.2 now (still over the limit); keep `all` and request a raise only (Central asks publishers to
reduce usage first).
Source: owner, 2026-12-12. R-BUILD-06, AC-BUILD-36, AC-BUILD-37, D-300, D-302.

### D-304 — Re-tag 0.3.1 after Central raised the limit

Sonatype raised the namespace's file limit. The changelog dates 0.3.1 again and the docs site names it (AC-BUILD-36).
`v0.3.1` moves to this commit, so the release builds with D-303's checksum setting; the failed deployment published
nothing under 0.3.1, so no consumer can have resolved the old tag's artifacts.

Source: owner, 2026-12-12. R-BUILD-06, AC-BUILD-36, D-302, D-303.

### D-305 — 0.4.0 is a hardening release

Release 0.4.0 (M20 through M23) adds no feature. It fixes defects by shared cause and adds a CI check for each cause.
New startup failures ship in 0.4.0 with an upgrade note. The "Later" scope of the roadmap stays unscheduled.

Alternatives: a 0.3.2 patch first, which would split the same fixes over two releases.
Source: owner, 2026-12-28. R-ROAD-01, INV-4.

### D-306 — Fixed-name Boot resources in a module

Boot loads some resources from every class-path root by name, so a `none` module's JAR would still contribute them
(INV-2). A module's root `schema*.sql` or `data*.sql` fails startup in every mode. `META-INF/spring.factories` fails
too, once M21.2 has checked the rule against real libraries packaged as modules; keys that turn out to be needed are
listed as exceptions there. The host's own roots are exempt, as for TL0094.

Alternatives: a report-only finding (leaves INV-2 broken silently, against INV-4).
Source: owner, 2026-12-28. INV-2, INV-4, R-CONF-01, D-269.

### D-307 — The internal gateway target fails startup outside Tomcat

The internal target relies on Tomcat (D-158). A host that serves an internal audience route on another servlet
container fails startup with a TL code that names loopback as the alternative, instead of failing each request.

Alternatives: support for Jetty (no request for it yet).
Source: owner, 2026-12-28. INV-4, D-158.

### D-308 — A launcher-session recording belongs to one JVM

Without Maven's prepare and finalize goals, nothing tells a second JVM of the same run from a reused run id, and the
code already rejects it. R-TEST-07 drops the sentence that allows several JVMs to share such a run (M23.2).

Alternatives: a prepare and finalize pair for other build tools (no user yet).
Source: owner, 2026-12-28. R-TEST-07.

### D-309 — Repository conditions and keys follow Boot

MongoDB uses Boot's imperative repository condition. With no explicit type or with
`spring.data.mongodb.repositories.type=imperative`, module repositories can register. Both `none` and `reactive`
disable that scan. An uncovered repository still triggers TL0024.
Topolith no longer reads `spring.data.mongodb.repositories.enabled`. Only JPA reads
`spring.data.jpa.repositories.bootstrap-mode`. JDBC, R2DBC and MongoDB use Spring Data's default bootstrap mode.

Alternatives: keep the boolean and the three bootstrap-mode keys as Topolith extensions. That puts keys in Boot's
namespace that Boot ignores.
Source: M20.1 name contract. INV-4.

### D-310 — Event delivery across startup and listener downtime

Modulith can resubmit an outstanding publication on a listener thread while the publisher context is still
refreshing. Cloud Stream waits up to `sendTimeout` for Spring Integration to allow dispatch. The refresh thread
cannot wait for its own progress, so a send there fails immediately. Stopping or destroying the transport
releases waiting senders.

Register cancellation when creating the managed transport. A listener task can first call send when its
executor drains the queue during failed refresh. For executors initialized later, register cancellation as
a dependent so Spring runs it before joining their tasks. Looking up executor types on the sending thread
can call `FactoryBean.getObjectType()` outside the timeout. The transport observes executor initialization
instead. `CloudStreamLifecycleTest.ac_evt_41_*` covers a listener registered between two waiting sends, a task
queued until destruction, a lazy executor and a factory that records type queries.

A new native Kafka group starts at the earliest retained offset unless the host sets `auto.offset.reset`.
On assignment, commit the starting position for each partition without a committed offset, including when the
host chose `latest`. This preserves the group's position if it stops before receiving its first record.

Alternatives: dispatching during refresh can leave the restart publication failed. Starting at Kafka's default
`latest` on every assignment without a commit can skip events published while a listener was down.
Source: owner, 2026-12-28. INV-6.

### D-311 — Check the signed zip before publishing (M20.3)

Amends D-300. The release profile sets `skipUpload` and keeps D-303's required checksums. Maven builds and signs
once. CI and the release workflow check the zip, including its entry paths and artifact versions. The publish step
checks the bytes it sends to Central itself, and only that step receives Central credentials. Dry runs stop after
verification.

Upload once with automatic publication and print the deployment id immediately. Retry transient status failures
within the 7200-second wait for `PUBLISHED`. Report Central's validation errors on failure. A lost upload response,
an HTTP 408 or any other timeout requires checking the portal before another attempt, since the first request may have
succeeded. So does a successful reply that isn't a deployment id: its text is never printed, as it could hold the
credential. A status reply naming another deployment is ignored.

Alternatives: running a second `deploy` after verification would rebuild and re-sign the artifacts, uploading
different bytes from those checked.
Source: M20.3. R-BUILD-06, AC-BUILD-37, AC-BUILD-39.

### D-225 — Unreadable inputs

An input the report could not read is an input it could not analyse, so a blocker it would have produced may be missing.
`inputs.unreadable` lists each one, sorted: the dotted name of a class ASM cannot read (a class file ASM cannot parse: a
version newer than it supports, or a corrupt or truncated file) and the path of an XML, YAML or JSON migration that does
not parse. The scope is what the analysis actually consulted, never a class-path sweep. Every migration is parsed,
whichever module it belongs to. A class is listed when it is scanned (host output and module packages) or when an
analysis step looks it up (for example the contract types a module provides). A dependency class nothing looks up is not
listed, even if ASM cannot read it. ASM cannot read a class when its version is newer than ASM supports or its file is
corrupt or truncated; only the ASM read is guarded, so a failure elsewhere in the analysis still fails the goal. A
changelog is unreadable when it does not parse, never for size: the YAML reader has no code-point limit.
`skipped-classes` is the number of unreadable classes. `topolith:report` logs a WARN naming the inputs and, under
`fail-on=blocker`, fails with TL0083 even when there is no blocker; with blockers too it reports TL0083 and TL0082
together. Under `none` it succeeds. Messages, the WARN and the TL0081 note name at most ten inputs, then "and N more";
the report keeps the full list. TL0081 mentions the skipped classes, since an unreadable module class looks like an
absent implementation. The key is additive under D-223.

`topolith:report` also skips `pom` packaging with an info log, fails with a "compile the host first" message when the
host's classes directory is missing, and builds TL0082 as a `Diagnostic` with fix text like TL0081.

### D-224 — Listed, inferred and schema-qualified blocker rules

The report models the moved module as exposed. It reads the listed set as `ModuleDeclarations` does: the
`@TopolithModule` of every `package-info` class of the module package (a package split across jars has several), when
its `id` matches, unioned and intersected with the module's `provides`. A listed contract method is unroutable only when
its own declaration has no `@HttpExchange`-family annotation (TL0026), since D-125 registers a route for it. An inferred
contract method is unroutable without a module controller method that is mapped (TL0044), or when neither the contract
nor an interface extending it carries `@HttpExchange` on the type or a method (TL0026's client check). Then the fix
names both annotating the contract and a `remote.http-interface` mapping (D-49), because the search covers only the host
output, module packages and API packages. Two near misses of the same kind are `UNROUTABLE_CONTRACT` costs, one per
contract with the affected methods in `members` and no `member`. One is an extending HTTP interface carrying
`@HttpExchange` for a contract that carries none, keyed `contract` and `http-interface`. The other is a contract that
carries `@HttpExchange` with methods lacking their own annotation, keyed `contract`, and listing only methods a module
controller serves. A method is mapped, as `RouteCoverageCheck` sees it, when the concrete method or an interface
declaration of it carries a `@RequestMapping`-family or `@HttpExchange`-family annotation; a method with neither, for
example one only under a type-level `@HttpExchange`, is no handler method and is a TL0044 blocker, even beside the D-49
cost. What Topolith does not check at startup is a controller that maps the method itself while the contract's own
declaration lacks `@HttpExchange`, which a remote client cannot call. A `@Controller` or `@RestController` class is the
only handler type the report recognises, as in Spring Framework 6.

A table is `(catalog, schema, name)` on both sides: `@Table`'s `catalog` and `schema`; Liquibase `catalogName`,
`schemaName` and `tableName`; the last three parts of a dotted SQL name. Equal names with the same parts, or both
unqualified, are a `SHARED_TABLE` blocker. A part named on one side only is a cost, since the default schema is not
visible. A catalog or schema containing a Liquibase `${...}` placeholder is unknown the same way, even when both sides
name the same placeholder: a cost that names the placeholder. Different parts are no finding; a script with both kinds
of match reports the stronger. `table` evidence is the moved entity's dotted name. Physical naming strategies join the
D-222 limits. A listened event is checked for prohibited types only when some descriptor on the host class path
publishes it (D-208), and contracts of `requires` modules stay checked (R-ARCH-02). Severity can now vary within a kind;
that is additive under D-223.

Rejected: a Spring-context parity test in `topolith-tooling`. Tooling has no Spring dependency, even test-scoped. Its
fixtures add Spring annotations by bytecode rewriting, and D-214 keeps it off the runtime modules. Fixture tests cover
each rule instead (AC-REP-07, AC-REP-09, AC-REP-21).

### D-223 — Named finding evidence and report versioning

`ExtractionReport.Finding` is `(Kind kind, Severity severity, Map<String, String> evidence, List<String> classes,
List<String> members, String message, String fix)`. `evidence` names each role in the finding, such as a frozen
reference's `from` and `to`, with fixed keys per kind (R-REP-01 vocabulary). It keeps insertion order, is copied and
unmodifiable, and rejects null keys and values. `classes` and `members` stay and list every name involved, in
analysis order, unsorted. Some kinds involve several call sites, peers or callees, which a string map cannot hold.
Findings sort by severity, kind, classes, members and evidence, with message and fix breaking ties. JSON writes
`evidence` as an object between `severity` and `classes`; Markdown writes one `evidence.<key>` row per role after
`severity`. No report value names a local path: a migration is named by its class-path-relative path, so a
directory host and the same host packaged as a jar give identical reports. The keys `test` and `call-site` are
reserved for M13.

`report-version` stays 1 for additive changes: new kinds, new optional keys (including new evidence keys) and new
`inputs` counts. Consumers must ignore unknown keys and kinds. Removing or
renaming a key or constant, or changing a key's meaning, bumps the version. `Options` grows only through
`Options.defaults().withX(…)`. Until 0.2.0 is tagged, M13 may add record components to the `@Incubating` records
without a version bump.

A CI tool reading the JSON (D-211) can tell an inbound frozen reference from an outbound one without parsing the
free-text message, and M13 can add test and call-site evidence without packing more meaning into `members`.

### D-222 — Fixed bytecode visibility limits

`ExtractionReport.notVisible()` returns an immutable list of R-REP-02's fixed limits: reflection; SpEL; Spring Data
derived and native queries; string-built SQL; calls through a dependency absent from the host class path; and
higher-order calls outside the listed JDK iteration methods. The list participates in report equality and hashing.
Markdown includes a "Not visible to bytecode" section and JSON a `not-visible` array, including for reports with no
findings. The unreleased report version stays 1 (AC-REP-16).

### D-221 — Structured extraction findings

The incubating report exposes a structured `ExtractionReport.Finding` with kind, severity, involved classes and
members, message and fix. Severity is `BLOCKER`, `COST` or `INFO`. D-223 adds named `evidence`, keeps the lists in
analysis order rather than sorted, and fixes the `Kind` constants, the JSON vocabulary and the versioning rule in
R-REP-01. Markdown groups findings by severity; JSON emits one object per finding with the record's fields. This gives
both writers the same evidence and fixes (R-REP-02, AC-REP-02).

### D-219 — Loop call origins and iteration

A call site's origin is its enclosing source method, including transitively through lambda bodies. A method reference
targeting a contract method counts as one call site at the `invokedynamic` in its enclosing method. A call is in a loop
if it lies inside a backward branch of its origin method, its lambda's creation or an enclosing lambda's creation,
transitively, is inside a backward branch of that method, or its lambda or method reference is passed directly to a
method that is, overrides or inherits `Iterable.forEach`, `Map.forEach` or `Iterator.forEachRemaining`, or to a
`java.util.stream` operation. It is a cost, never a blocker (D-212). Other higher-order calls are listed in the report's
"not visible to bytecode" section.

`forEach` and stream pipelines are common forms of chatty calls. Spike 1 found zero parity differences after lambda
origin normalization across 32 classes and 141 invokedynamic sites.

### D-220 — Report input and index shape

The incubating report API returns the selected module id, version 1, input counts and findings. Its class-path model
retains source-qualified inputs in host class-path order, sorting resources within each entry. Migrations are only
resources under `db/` with extensions `.sql`, `.xml`, `.yaml`, `.yml` or `.json`; `db/modules/<id>/**` belongs to
`<id>` and all other `db/**` migrations are unattributed, without content sniffing. Class and resource bytes are
read on demand; multi-release entries and `module-info.class` are excluded. The index initially parses host output
directories and declared module packages (including subpackages), resolving other classes lazily and skipping
unsupported ASM class versions per class. Identical module/API descriptors are deduplicated; conflicting content
for the same id fails with TL0006.
The public incubating tooling surface consists of `ExtractionReport.analyze(List<Path>, String, Options)`, its
returned report accessors, `Options`, `InputsSummary` and `ReportWriters`; the class-path model and index are internal.
The internal call-site index retains both bytecode and enclosing source origins, instruction indices, physical
backward-branch flags and transitive lambda-creation loop context. Method references remain single dynamic sites
(D-219). Serializable lambda reconstruction emits no call or dynamic sites.

### D-158 — Internal target error responses (M20.1)

When a target throws before committing and no global page can answer, discard the partial response body.
Without a global page or its dispatcher, or when the page fails before committing, keep the original error
status and the target's headers except Content-Type and Content-Length. Omit Tomcat's error report.

In `InternalTargetTest.ac_aud_31_failed_page_keeps_the_challenge`, both placements keep the target's
`WWW-Authenticate` on a 401. Tomcat also keeps the header the failed page added. The internal target drops
that header and restores the target's values if the page changed them
(`TargetRequestTest.ac_aud_31_error_dispatch_status`).

### D-160 — Private loopback key and source-path gate (M9.8)

`X-Topolith-Loopback-Key` carries 256 `SecureRandom` bits encoded as unpadded base64url, regenerated per gateway
context start and compared as ASCII bytes with `MessageDigest.isEqual`. A `FilterRegistrationBean` at highest
precedence rejects local gatewayed source prefixes on `REQUEST` without the current key using `sendError(404)`, so
the host's normal error page renders the same error body as an unknown path. It hides the header through every
servlet header accessor before SCG, security or application handlers run, including `ERROR` and `ASYNC` dispatches.
Only `REQUEST` checks the source-path gate; `FORWARD` passes through.

The HTTP target adds the key only to a private header copy at its final loopback proxy exchange, after route and
request-header filters; external hops remove it. Only internal and loopback source prefixes are gated. A host without
a gateway installs no gate; an all-none gateway installs no servlet filter and creates no key. The credential stays
private, never logged or exposed (R-AUD-06, AC-AUD-22, AC-AUD-23). This prevents direct gateway bypass while preserving
in-process forwarding, loopback parity and token pass-through to external providers.

### D-161 — Two-placement servlet test base (M9.8)

`TopolithPlacementTest` is an `@Incubating` abstract base with inherited JUnit 6 `@ParameterizedClass` and
`@EnumSource(INTERNAL, LOOPBACK)` (`@ParameterizedClass` is experimental in JUnit; the base inherits that status
under `@Incubating`). The helper does not enable the by-value proxy (R-TEST-04). Without junit-jupiter-params
`withPlacement` throws an `IllegalStateException` naming it. A subclass names one module in `super(id)` and uses `withPlacement(runner)`
to configure each test's `WebApplicationContextRunner`; `placement()` exposes the invocation's mode. This shares
R-TEST-01's property selection and loopback remote-setting clearing without altering cached Spring test contexts.
Every callback owns a fresh context that the runner closes. Other modules remain explicitly configured by the test.
JUnit Jupiter Params is optional for consumers using other helpers. The library's own test serves a plain audience
route, keeping SCG off its runtime classpath. Gateway parity tests depend on spring-test; the reverse gateway test
dependency is removed and gateway production's INV-7 checks live in `GatewayLayeringTest` downstream.

This amends D-80's blanket exclusion of a runner: the existing three-placement contract matrix still uses concrete
subclasses, while this narrower servlet helper runs one class twice. It needs no custom context cache, JUnit
extension or shared mutable mode, and uses the project's JUnit 6.1.3 support (R-TEST-05, AC-TEST-30, AC-AUD-20).

### D-162 — JDK HTTP client custom Host difference (M9.8)

`SetRequestHostHeader` is a documented placement difference when SCG's HTTP hop uses the JDK client: the JDK client
discards its custom `Host` and derives the wire header from the target URI. An internal servlet forward retains the
filter's custom `Host`. `PreserveHostHeader` is subject to the same client restriction when preserving a host that
differs from the target URI. This also applies to external HTTP targets. Topolith does not change the JVM-wide
`jdk.httpclient.allowRestrictedHeaders` property or choose a different HTTP client to bypass that restriction.
AC-AUD-20 pins the internal and loopback `SetRequestHostHeader` outputs explicitly; its other family comparisons
retain equality. An adopter requiring a custom wire Host must configure an HTTP client that supports it. SCG's
`Uri` and `RequestHeaderToRequestUri` fail startup with TL0058 on every Topolith gateway route (D-159, D-166).

### D-163 — Once-per-request filter markers belong to a target hop (M9.8)

Before the internal forward, the target wrapper removes inherited attributes ending in Spring's
`OncePerRequestFilter.ALREADY_FILTERED_SUFFIX` (`.FILTERED`). Its existing attribute journal restores the gateway's
values in the forward's `finally` block, including denied or failed target requests. The same filter instance can
therefore run once on each hop while its gateway invocation remains active, as it does on the two HTTP requests of
loopback. This uses Spring Web's marker convention and adds no Spring Security dependency or servlet registration.

AC-AUD-21 runs one shared once-per-request security filter in separate gateway and target chains, makes authorization
depend on its result, and compares allowed, target-denied, gateway-denied and failed-handler decisions, including all
low-cardinality `http.server.requests` tags in both placements. The target dispatch is `FORWARD` internally and
`REQUEST` on loopback; the gateway's active marker survives successful, denied and failed target hops.

### D-164 — Audience actuator table (M9.9)

The additive top-level `audiences` object is keyed by audience name. Each entry has `path` and, for an enabled
gateway, `modules` keyed by module id, containing `served`, `clientPrefix`, `sourcePrefix`, `target` and `filters`.
Targets are `in-process`, `loopback`, a credential-stripped URL, `lb://<service-id>`, or `not served`. Filters contain
resolved operation names, audience list then module list, without arguments. Unserved modules have an empty list.
Without listed audiences the object is empty; without the optional gateway module source paths remain available.
The gateway module supplies resolved names through an internal boot type, preserving INV-7 (AC-AUD-25).

### D-165 — Gateway paths resolve within the dispatcher servlet path (M9 gate)

Gateway source rewriting, the internal dispatch and the bypass gate resolve a request's path within the dispatcher
servlet path (`spring.mvc.servlet.path`) as Spring MVC and Spring Security parse it, so a non-root servlet path works for
gateways as for contracts (D-82) and audience routes (R-AUD-02, R-AUD-05, R-AUD-06). The source path sent to a loopback
target excludes the servlet path, which the loopback base URL already carries (D-82); the internal target dispatches to
the servlet path followed by the source path, and the forwarded URI and headers carry both. The bypass gate matches
source patterns on the path within the servlet path (AC-AUD-22). A path a filter rewrote that no longer starts with the
client prefix is kept whole, as before; a rewritten path that carries the context and servlet path has them removed.

### D-166 — TL0058 on every Topolith gateway route (M9 gate)

TL0058 rejects `Uri` and `RequestHeaderToRequestUri` on every served Topolith gateway route, internal, loopback and
external. Topolith's target decides the hop in every placement, so a filter that chooses the URL would be silently
ignored. This amends D-159 (rejection was internal only) and D-162 (its last sentence recorded a no-op). Adopter filters
are still not checked.

### D-167 — Audience routes are Spring MVC only; audience filters and path segments checked (M9 gate)

A reactive host that lists an audience (`topolith.audiences.<a>`) declared by an internal or loopback module fails with
TL0028, since audience remapping is MVC only and the controllers would otherwise be mapped at their plain paths. This
amends D-139 and the TL0028 row. A reactive host listing nothing, or only audiences of `none` or `external` modules,
stays green; an exposed or loopback module's TL0028 message still comes first. `gateway.filters` of an enabled gateway
audience are resolved (TL0057) even when every declaring module is `none`, and the result is discarded. Audience
and gateway client paths need literal segments: each non-empty, an RFC 3986 `pchar` run without `%` or `;`, not `.` or
`..`; trailing slashes stay tolerated. Violations are TL0053.

### D-168 — A host route under a served client prefix fails TL0053 (M9 gate)

Topolith's gateway `RouterFunction` is served by `RouterFunctionMapping` ahead of `RequestMappingHandlerMapping`, and
ahead of or behind another `RouterFunction` by bean order, so a host route under a served client prefix would be
silently shadowed or silently win (INV-4). Once every handler mapping exists (`RouteCoverageCheck`), TL0053 names both
the route and the client prefix for: a `RequestMappingHandlerMapping` pattern; a `RouterFunction` bean other than
Topolith's own `topolithGatewayRoutes` (predicate paths, nested paths joined), which includes SCG's property routes
(`routes[*]`, `routes-map`, shortcut or expanded form) through its `gatewayCompositeRouterFunction` bean, reported once.
A route is under a prefix when its leading literal segments (before the first `*`, `{` or `?`) equal or extend the
prefix's, or when its pattern can match the prefix or a path below it (`PathPattern` against the prefix and
`<prefix>/x`), so `/api/mobile/{id}`, `/api/**` and `/api/mobile/order*` clash with `/api/mobile/order`. A host
catch-all (`/**`) or a client prefix of `/` therefore fails too. Not checked: Topolith's own mappings, which D-151
already covers, namely audience handlers (the gateway's targets) and contract or listed routes under `/<id>`; actuator
endpoints and static resources, which are not `RequestMappingHandlerMapping` entries; and routes built from custom
predicates that do not expose a path. A plain, non-audience controller of an internal module is checked like a host
controller, but D-44 leaves an unexposed module's plain handler unmapped and an exposed one lies under `/<id>`, so in
practice only host routes and the other `RouterFunction`s can clash. Servlet hosts with a served gateway route only.

### D-169 — Per-audience gateway request matcher; matchers within the servlet path (M9 gate)

Per audience with a served gateway route, a `@Incubating` `AudienceRequestMatcher` bean
`topolithAudienceGatewayRequestMatcher.<audience>` matches every served client prefix of that audience, including
`gateway.modules.<id>.path` overrides, so a security chain protects the gateway hop with one matcher and a moved module
cannot fall outside it. It reuses `AudienceRequestMatcher` through a second public constructor
`(String audience, List<String> paths)`; no new class. No bean exists for a gateway that is not enabled or whose
declaring modules are all `none` (INV-2), nor without Spring Security's web module or a servlet host. Registration is
idempotent for AOT, like the source matcher. Both matchers now take the dispatcher servlet path (`spring.mvc.servlet.path`)
as their base path, from the request's path mapping (D-165): before, a prefix was matched against the full path, so
under a non-root servlet path the source matcher missed its own routes.

Amendments in the gate. A request belongs to the dispatcher servlet by its configured path (Boot's
`DispatcherServletPath`, read on the first request from the web application context, falling back to the servlet name
`dispatcherServlet` only when none exists), not by name, so a renamed dispatcher keeps its matcher and gate: with a root
path the mapping is the default or root one, otherwise a path mapping at that servlet path. A request another servlet
serves (a path-mapped `/legacy/*`) or one without a mapping matches nothing, and the bypass gate (R-AUD-06) does not
apply to it, since source routes exist only in the dispatcher; without the configured path the gate covers every mapped
request. The `AudienceRequestMatcher` constructor rejects a null or empty path list. None routes are validated, not
built: an audience's filters of a module in mode `none` are looked up, their arguments matched and converted (TL0057,
TL0058), but no operation is invoked, so no circuit breaker or rate limiter is registered for a route never served; the
audience's filters are checked once per audience. A factory that throws or returns null is caught only on a served route.

### D-49 — Separate HTTP interface (M2.5)

`topolith.modules.<id>.remote.http-interface.<contract FQN>=<interface FQN>` maps a provided contract to a
loadable interface extending it and carrying `@HttpExchange` on the type or a method. Invalid interfaces fail TL0026
naming the module, contract and interface. A mapping for a non-external module or an unprovided contract fails TL0003.
Mapping keys are case-sensitive class names and must come from a case-preserving property source; environment variables
are unsupported for these mappings. The mapped interface is registered in the module's HTTP group and its proxy supplies the contract. A provider controller
implements the HTTP interface and is exposed under `/<id>` (D-44); the contract needs no spring-web annotation.

### D-48 — Client customization (M2.5)

The host declares `ModuleClients.configure(id, customizer)` as a bean. Unknown or non-external ids fail
TL0003 naming `topolith.modules.<id>.mode`. The customizer cannot replace the base URL or request factory; attempts
to do so fail, preserving the Topolith URL and timeouts. Replacing the URI factory, default URI variables, interceptor list or message converters and cloning the
builder are also rejected, preserving error response translation. Topolith retains its error advice.

### D-51 — Translation through Spring Cloud CircuitBreaker (M2 gate)

With Spring Cloud CircuitBreaker on an external group, translation sees through the breaker's no-fallback wrapper; a rejected call is
`ModuleUnavailableException`. Commons' `CircuitBreakerAdapterDecorator` runs each exchange through
`CircuitBreaker.run`; with no fallback it throws `NoFallbackAvailableException(cause)`, so `ContractCallTranslator`
also maps the cause of a `NoFallbackAvailableException` (found by class name; a host's own wrapper exception is left as thrown) when it would map that cause itself, a `java.util.concurrent.TimeoutException` cause (the time limiter) becomes kind `timeout`, and a `CallNotPermittedException` (found by class
name, no breaker library dependency) becomes `ModuleUnavailableException` of kind `circuit open`. A
`NoFallbackAvailableException` with no mappable cause propagates unchanged, since it also wraps ordinary failures.
This amends D-12: retry and circuit-breaker settings are not rebuilt on refresh until M7 (Q-23). Amended by D-102,
D-104 and D-105: R-EXT-15 configures the per-group breaker, R-EXT-14 and R-EXT-15 share the D-51 unwrap in one
outcome classifier, and R-EXT-08 rebuilds an external module's retry and circuit-breaker settings on refresh.

### D-52 — Client configurer name and incubating exception (M2 gate)

`ModuleClients.configure(id, customizer)` replaces `restClientBuilder`; it returns a group configurer (a
`RestClientHttpServiceGroupConfigurer`), not a builder. `ModuleUnavailableException` is `@Incubating` like every public
type until 1.0. Amends D-48 (the method name) and D-43 (the exception's stability).

### D-53 — Server-side implementation of a contract (M2 gate)

The contract's server-side implementation is the module's `@RestController` (it may delegate to a non-contract
service); a service-only implementation is exposed through a D-49 separate HTTP interface. Amends D-3 and RFC 0001 §5.

### D-54 — Topolith contract types in business code (M2 gate)

INV-1 reads "...the optional `@TopolithModule` on `package-info.java` and the types of
`io.github.rey5137.topolith.contract`". Amends INV-1; Q-20's ArchUnit rule already allows the `annotation` and
`contract` packages (D-43).

### D-55 — Scope of exception parity (M2 gate)

INV-6's "same exception types" covers declared contract exceptions and `ModuleUnavailableException` (D-43) in 0.1.
Undeclared exceptions are outside the type guarantee; a later parity mode may wrap them at the internal boundary behind
the P-2 switch. Amends INV-6; Q-22 stays open.

### D-56 — Descriptor-driven architecture rules (M3.1)

`TopolithArchitecture` (`topolith-spring-test`, `@Incubating`) has `verify()` (descriptors from the context class
loader), `verify(ClassLoader)`, `verify(modules, apis, JavaClasses)` and `rules(modules, apis)`, which returns the six
`ArchRule`s in `TopolithArchitecture.Rule` order (non-API access, undeclared dependency, `requires` cycles, descriptor
consistency, Topolith dependency, contract types); `rule(Rule, modules, apis)` finds one by constant (D-64). Every rule fails by default (D-4), so `verify()` also fails when it finds no module
descriptor. `verify(ClassLoader)` finds the descriptors and the classes through that loader, and test classes
(`ImportOption.DoNotIncludeTests`) are not checked.

- **Owner.** A class is owned by the module whose descriptor lists its package as an api package (exact match, also
  outside that module's `package`); otherwise by the one module whose `package` contains it; otherwise by none. Nested module packages, or another
  module's api package under a module's package, are a TL0017 failure of the consistency rule (the check startup
  uses, shared through `Descriptors.nesting`), never resolved by longest match: such a class has no owner.
  Classes owned by none, and the `contract` and `annotation` packages (D-54), are never checked as targets.
- **Access.** A dependency from module A to module B's class outside B's api packages fails; to B's api package it
  fails unless B is in A's `requires` or `optional`. A module's own classes, a controller implementing its own contract
  included (D-53), are never flagged.
- **Cycles.** The `requires` cycles of core's `ModuleGraph` (TL0008) fail the check; `optional` edges never do. Only
  TL0008 is reported under this rule.
- **Consistency.** Duplicate module ids (TL0006) and an api package listed by more than one descriptor id fail under
  their own rule: no owner is picked silently (INV-4).
- **Contract types.** The contracts are the public non-annotation interfaces of a module's api packages, narrowed to the
  descriptor's `provides` (binary names, `Outer$Inner` for a nested contract) when it lists any. Inherited
  methods and the generic arguments of the super-interfaces are checked too. A contract method may not use, in its
  return type, a parameter or a generic argument at any depth, a type that is or
  extends `org.springframework.data.domain.Slice` (so `Page`),
  `java.util.stream.BaseStream` (so `Stream`), `java.io.InputStream`, `org.hibernate.proxy.HibernateProxy`,
  `org.hibernate.collection.spi.PersistentCollection` or `java.lang.reflect.Proxy`, or one annotated
  `jakarta.persistence.Entity`. All are matched by name, so no Spring Data, JPA or Hibernate dependency is needed.

### D-57 — Frozen verify and baseline generation API (M3.2)

`TopolithArchitecture` (`@Incubating`) adds `frozenRules(modules, apis)` (each of the six D-56 rules except descriptor consistency (D-64) wrapped
in ArchUnit's `FreezingArchRule`, store entry keyed by the rule's fixed description) and `verifyFrozen()`, `verifyFrozen(ClassLoader)`
and `verifyFrozen(modules, apis, JavaClasses)`. The store is ArchUnit's, configured in `archunit.properties`
(`freeze.store.default.path`); `allowStoreCreation` stays false and `allowStoreUpdate` true, so a new violation fails
and a fixed one is dropped.

- **No store** (`stored.rules` absent): `verifyFrozen` freezes nothing and behaves exactly as `verify`: clean classes
  pass, a violation fails with the normal `AssertionError`. Nothing is created.
- **Store without a Topolith rule** (an adopter's own frozen rules only, or a rule text changed): fails naming the
  rule and `freeze.store.default.allowStoreCreation=true`; nothing is recorded silently.
- **Opt-in:** `allowStoreCreation=true` for one run records the first baseline (and adds missing rules).
  `freeze.refreeze=true` only re-records an existing store; it does not create one.
- The cycle rule reports from `finish` and freezes by message text; the consistency rule is never frozen (D-64).
- A custom `freeze.store` class is used by `verifyFrozen` as configured, without the missing-rule check.

`TopolithBaseline.generate(modules, apis, outputDir)` (and `generate(outputDir)` for the descriptors on the context
class loader) is called from an adopter test or `main`; there is no Maven plugin. It reads the store entry of the
non-API access rule only, whose messages start `<referencing class> -> <referenced class>: `, and writes one sorted,
de-duplicated `META-INF/topolith/baseline/<id>.txt` per referencing module (owner of the referencing class); a stale
file of a listed module with no violation left is deleted after the new files are written. Array-typed
dependencies are skipped (the component dependency is reported separately). `generate` rejects a custom
`freeze.store` class with an `IllegalStateException`, and `generate(outputDir)` fails like `verify` when no module
descriptor is found. The format reader and writer are the JDK-only
`io.github.rey5137.topolith.core.BoundaryBaseline`, in `topolith-core` so `topolith-spring-boot` (M3.3) can read the
resource without depending on ArchUnit.

### D-58 — Malformed packaged baselines (M3.3)

A malformed packaged boundary baseline fails startup with TL0030 naming the resource and bad line. Regenerate
class-reference lines with `TopolithBaseline.generate`. Repair a malformed `table` line by hand using its canonical
pair. The data-ownership writer generates table lines from `warn` runs subject to R-ARCH-03. The baseline is read
only from the descriptor's root (D-63).

### D-59 — Topolith dependencies in module code (M3.3)

ArchUnit rejects dependencies from module or API code to `io.github.rey5137.topolith..` except its `annotation..` and `contract..` packages (D-43, D-54).

### D-60 — Host scans and auto-configuration back-off (M3.3)

A host component, servlet-component or configuration-properties scan at or above an internal module package fails TL0018, except for the standalone module's own package and scans that exclude the module's components. An internal module default-candidate bean that makes an auto-configuration's `@ConditionalOnMissingBean` back off fails TL0031 naming the module, bean and auto-configuration. Declare the bean `@Bean(defaultCandidate = false)` and inject it with a qualifier, or move it to the host. Persistence beans covered by TL0019 stay TL0019.

### D-61 — Other module registration resources (M3.3)

A bean definition is owned first by its declaring or factory-method class; API package classes are shared and do not
confer module ownership. Otherwise, its resource belongs to a
module when its path lies under that module’s package directory, or when it is inside a JAR containing only that
module’s descriptor. A directory classpath root alone does not confer resource ownership.

Boot 3 and later ignore the `META-INF/spring.factories` EnableAutoConfiguration key, so it is not checked. When actuator management auto-configuration is present, startup reads `META-INF/spring/*ManagementContextConfiguration.imports` resources and fails TL0007 naming the resource if an entry belongs to a non-internal module. The resource is checked directly because the management child context is never seen by the main context's bean-factory post-processor. The guard for excluding Topolith auto-configuration while a module is internal is D-111 (Q-13).

### D-62 — Test modes and mock servers (M3.4)

`topolith-spring-test` offers repeatable `@TopolithModuleMode` annotations for Spring Boot tests and an explicit
`TopolithTestModes` builder for an `ApplicationContextRunner` or `DynamicPropertyRegistry`. Unnamed modules remain
unset. An external annotation creates a context-owned `TopolithMockServer` and `@TopolithMock` injects it into a test
field. The context cache key includes the mode declarations. The builder accepts a server or a base URI; it only sets
properties. Each server listens on an ephemeral loopback port, serves stubs under the fixed `/<id>` prefix, records
requests, and can reset or close. Its problem responses use the provider's contract-exception format. Unstubbed paths
return 404 without a Topolith problem. All new public types are incubating.

**M3 gate amendment.**
- *External selection and a host service id (A8).* The annotation and the builder's `external(...)` also set
  `topolith.modules.<id>.remote.service-id` to the empty string. Boot treats a blank value as unset (TL0003,
  `ExternalClientProperties`), so a discovery host does not fail TL0003 and the mock URL wins. `internal` and `none`
  leave the host's service id untouched. The key strings are built in one package-private function shared by the
  annotation and the builder, and the builder's mode methods drop an earlier selection of the same module.
- *Precedence (A9).* The annotation's property source stays first, so it overrides application config (INV-3: the host
  states every mode). It overrides application config only. After every context customizer has run, a
  `BeanFactoryPostProcessor` inspects the test-level property sources: `Inlined Test Properties`
  (`@SpringBootTest(properties)`, `@TestPropertySource(properties)`) and `Dynamic Test Properties`
  (`@DynamicPropertySource`, `TopolithTestModes.applyTo(registry)`), found by name, and each `@TestPropertySource` file,
  read again from the merged descriptors with placeholders resolved against the context's environment and the declared
  `factory`, so a placeholder location or a custom factory is covered whatever name the source gets. A
  `DynamicPropertyRegistrar` bean registers only while singletons are created, so the same check runs again on
  `ContextRefreshedEvent` (the refresh then fails). If one sets a
  key the annotation also sets (`mode`; for `external` also `remote.url` and `remote.service-id`) to a different value
  (compared trimmed, case-insensitive), it throws `IllegalStateException` naming the module, the key, both values and
  the source. For `external` the annotation's URL is a fresh port, so any test-level `remote.url` conflicts. With
  `TopolithTestModes.applyTo(registry)` alongside the annotation, an equal `mode` passes and anything else fails.
  Annotations on a superclass or enclosing class take part in the same check.
- *Mock problems (A10).* `problem(method, path, type, message)` derives the status as `ModuleExceptionResolver` does
  (merged `@ResponseStatus`, else 500; a non-error status becomes 500). The explicit-status overload throws
  `IllegalArgumentException` outside 400-599, and, with spring-web present, when the type's merged `@ResponseStatus`
  derives another status. Both overloads reject `ModuleUnavailableException` with `IllegalArgumentException` pointing
  to `unavailable(...)`, which is the only way to stub the provider's 503. `unavailable(method, path, downstreamModuleId)` writes 503, the
  downstream module id and the provider's fixed detail. The provider's logic is package-private in
  `topolith-spring-boot`, so it is copied, not widened (a parity test guards it); `spring-web` is an optional
  dependency and without it the derived status is 500. The mock writes the exception class it is given, while the
  provider writes the declared contract type (`ContractExceptions.declared`); a test passes the declared type. Left
  open at the gate: mapping to the declared type.
- *Reset between tests (A11).* Tests with the same mode declarations share one cached context and so one mock server.
  `TopolithMockTestExecutionListener` calls `reset()` on every context-owned `TopolithMockServer` (stubs and recorded
  requests) both before and after each test method, as Spring Boot's `MockReset` does for mock beans. The reset before
  the method clears what the context recorded while starting. The handshake request of the readiness check is made
  from a daemon thread (`VersionReadiness`) and can land after any reset, so the mock serves but never records it
  (D-65); `requests()` holds only the test's own calls. The reset runs before the user's `@BeforeEach`,
  so `@BeforeEach` stubs survive; a stub made in `@BeforeAll` is gone before the first method. The mock serves no
  built-in endpoint: `reset()` removes only stubs and requests, and an unstubbed path (including
  `/<id>/.topolith/handshake`) answers 404 before and after. The listener finds only the servers the customizer
  registered, by name and without eager init, so it creates no lazy bean; a `TopolithMockServer` bean a test declares
  itself is not reset.
- *Public surface (A12).* `TopolithContextCustomizerFactory` and `TopolithMockTestExecutionListener` are
  package-private (Spring loads them reflectively through `spring.factories`; a test covers it). The module id
  attribute is `id` on both `@TopolithModuleMode` and `@TopolithMock` (the former has two attributes, so `value` was not
  available there): `@TopolithMock("x")` becomes `@TopolithMock(id = "x")`, an accepted pre-0.1 break. A
  `TopolithTestModes` module named without a mode makes `applyTo` throw `IllegalStateException` naming it.
- *Problem title (parity).* The mock adds a `title` member, the status's HTTP reason phrase, as the provider's problem
  converter does (omitted when the status has no standard phrase or spring-web is absent for a non-500 status).

### D-63 — Baseline and startup-scan scope (M3 gate)

A module's packaged baseline is the `META-INF/topolith/baseline/<id>.txt` in the class-path root that holds
`META-INF/topolith/modules/<id>.properties`. `TopolithBaseline.generate` writes `<id>.txt` only into an output
directory holding that module's descriptor, skips modules whose descriptor is elsewhere, and fails with
`IllegalArgumentException` when the directory holds no module descriptor at all. The startup check (R-ARCH-05) reads
only that copy, fails TL0030 on a copy in another root, and scans only that root's classes for the module, so test
roots and other JARs neither add violations nor waive them. An internal module with no descriptor root fails with
`IllegalStateException`. Trade-off: a module whose classes span several main roots (for example Gradle
`classes/java/main` and `classes/kotlin/main`) has only its descriptor root scanned at startup; ArchUnit still covers
every root in the build. The startup reference set equals ArchUnit's dependency set for the non-API rule, proven by the end-to-end freeze ->
generate -> start test; neither checks called-member signature types, an accessed field's type, casts, array creation or
inlined constants, and `BoundaryParityTest` keeps them in step.
Amended at M3 gate step 2: the startup check reads `<id>.txt` from the module's descriptor root, or from a directory
root (never a JAR or nested JAR) that holds no module descriptor at all, so a committed `src/main/resources` copy works
on Gradle, where resources and classes are separate directories. This is a development-run allowance: a packaged app
(JAR, fat JAR) accepts only the descriptor root, so no JAR can widen another module's baseline; a test-resources
directory could also carry a baseline, but only in test runs. A copy in another module's descriptor root or in a
non-descriptor JAR fails TL0030, and two accepted copies fail TL0030 naming both; startup never merges them. The class
scan stays descriptor-root only. `TopolithBaseline.generate(outputDir, String... moduleIds)` writes the named modules
into any directory, deletes only their stale files and throws on an unknown id; the descriptor-gated
`generate(outputDir)` is kept unchanged.
Amends D-25, D-57, D-58, R-ARCH-03, R-ARCH-05 and AC-ARCH-15.
Alternatives: merge every copy (lets any JAR widen another module's baseline, P-4); mirror ArchUnit's test-location
patterns (does not solve the baseline owner and duplicates a path heuristic).

### D-64 — Stable architecture rule names (M3 gate)

`TopolithArchitecture.Rule` (`@Incubating` enum) lists the rules: `NON_API_ACCESS`, `UNDECLARED_DEPENDENCY`,
`REQUIRES_CYCLE`, `DESCRIPTOR_CONSISTENCY`, `TOPOLITH_DEPENDENCY`, `CONTRACT_TYPES`. `rule(Rule, modules, apis)` finds
one; `rules(modules, apis)` keeps returning all six in enum order, and `TopolithBaseline` looks up `NON_API_ACCESS`.
Each rule's description is a fixed key that carries no spec id: `topolith: non-API access`,
`topolith: undeclared dependency`, `topolith: requires cycle`, `topolith: descriptor consistency`,
`topolith: Topolith dependency`, `topolith: contract types`. ArchUnit's freeze store is keyed by the description, so the
keys are a compatibility surface: renaming one is a breaking change listed in the release notes, and moving to these
keys invalidates stores recorded under the earlier prose descriptions (re-record with `allowStoreCreation=true`).
Amends D-56 and D-57.
- **Consistency is never frozen.** `frozenRules` and `verifyFrozen` run `DESCRIPTOR_CONSISTENCY` unfrozen, and a store
  need not hold an entry for it: startup refuses those topologies (duplicate ids, contested api packages, TL0017
  nesting), so they are never legacy debt, and freezing them would let nested packages pass with every other rule
  skipping the ambiguous classes.
- **Nesting (TL0017).** The consistency rule reports TL0017 through `Descriptors.nesting(modules, apis)` (public in
  core, covered by the class-level `@Incubating`), the check `Topology` runs at startup. `Ownership` returns no owner
  for a package inside more than one module package; it never picks the longest.
- **`importPackages`** is package-private (only `verify(ClassLoader)` needs it); adopters with their own `JavaClasses`
  use `verify(modules, apis, JavaClasses)`.
Alternative: keep `List<ArchRule>` by position (already shifted once in M3.3; index-coupled tooling).

### D-65 — The version check is invisible to `requests()` (M3 gate)

The handshake request of R-VAL-04 comes from a daemon thread at `ApplicationReadyEvent`, and again after a client
refresh (D-50). It can therefore arrive after any reset (A11).

`TopolithMockServer` answers `GET /<id>/.topolith/handshake` from its stubs (404 when unstubbed, as before) but does
not add it to `requests()`. Every other request is recorded, including other methods and other `/.topolith/...` paths.
The path is copied from the boot module and guarded by a test.

Rejected:
- A public `@Incubating` readiness wait in `topolith-spring-boot`. It is a blocking primitive only tests need, it would
  miss D-50 re-checks, and it invites gating startup on a warning-only check (D-24, D-34).
- Holding Boot readiness until the check ends, which contradicts D-24 and D-34.
- Reflection from spring-test into the package-private `VersionReadiness`.
- Documentation only.

### D-50 — Client refresh mechanism (M2.6)

A refresh never replaces the group's `RestClient`, its proxies or the proxy factory advice (D-43), which the
`HttpServiceProxyRegistry` owns. `ExternalClientSwapConfiguration` adds one `RestClientHttpServiceGroupConfigurer` at
the lowest order, for external groups only (INV-2). After Boot's property, LoadBalancer's, D-43's and D-48's
configurers it installs two Topolith-owned delegates in the group builder: a `UriBuilderFactory` over
`<url>/<id>` (or `http://<service-id>/<id>`, which LoadBalancer resolves per request) and a `ClientHttpRequestFactory`
built with Boot's `ClientHttpRequestFactoryBuilder` and `HttpClientSettings` mapped from the group's
`spring.http.serviceclient.<id>.*` properties. Both read an `AtomicReference`. Because the D-48 guard still rejects a
host's `uriBuilderFactory` and `requestFactory`, the delegates stay Topolith's. LoadBalancer's configurer adds its
interceptor only when the startup base URL is `lb://`; a URL to service-id switch is therefore the TL0010 restart case
already required by R-EXT-08, and a service-id to service-id change works through the same interceptor.

`ExternalClientEndpoints.rebuild(id)` runs on a refresh that changes `remote.url`, `remote.service-id` (same kind),
`remote.connect-timeout` or `remote.read-timeout`. It validates with the startup TL0003 rules
(`TopologyResolver.checkRemote`) plus an `http(s)` URL check, recomputes the module's `topolithExternalClients`
properties (the source is replaced, never mutated), builds the new delegates and only then sets both references. A
validation or build failure restores the old source, keeps both references, logs TL0011 and records the failure for
the actuator until a later refresh succeeds. A request already created finishes on the old request factory, which is
not closed on swap (a small, accepted leak per refresh). After a successful swap the remote version check (D-22, D-24)
runs again for that module on a daemon thread.

Boot-side classes hold no Spring Cloud type. The public `@Incubating` `TopolithRefresh.apply(changedKeys)` takes the
changed property keys, computes the requested modes (`TopologyResolver.requested`), TL0010 and restart pending, and
calls `rebuild`; `topolith-spring-cloud` only maps an `EnvironmentChangeEvent` to it
(`TopolithRefreshListener`, registered by `TopolithCloudAutoConfiguration` under `@ConditionalOnClass`). TL0014 names
that listener class. The `topolith` endpoint adds a top-level `restartPending`; each module adds `requestedMode` when
it differs from `mode`, `restartPending` reasons (`mode`, `wiring`) and, while its last refresh failed,
`refresh: {status: failed, code: TL0011, message, at}`. Wiring is decided by the startup base URL: a refresh that moves it between load-balanced (`lb://`, whether set by
`remote.service-id` or an `lb://` `remote.url`) and a direct http(s) URL is a wiring change (TL0010, restart
pending, no swap). A removed timeout falls back as at startup: the group key, then Boot's global
`spring.http.clients.*`, then 2s/5s. A change to `topolith.standalone` re-runs the mode comparison. A refreshed mode that
does not resolve is still a requested mode change: TL0010 names the running mode and the raw value, with the hint
that startup would fail (TL0003), and restart is pending until the value matches the running mode again. Default URI
variables are protected like the base URL (D-48), because the swapped URI factory would drop them. Boot's own `ssl`, redirect and cookie settings of the group
are mapped once at startup and carried into each rebuild; only the two timeouts change.

A host's own `RestClientHttpServiceGroupConfigurer` that sets `requestFactory` for all groups, without a guard for
Topolith's external groups, may win over the swap (it runs at the same lowest precedence order), so refreshed timeouts
would not apply to that group. A refresh that changes only Boot keys (`spring.http.serviceclient.<id>.*`,
`spring.http.clients.*`) is restart-only: it is not applied and not checked against Topolith's keys until the next
start.

### D-44 to D-47 — Exposure, caller URL, security hook and transaction boundary (M2.4)

- **D-44 Exposure.** `topolith.modules.<id>.expose.enabled` (default `false`, so a monolith serves nothing). It governs
  every handler that `ModuleHandlers.internalOwner` assigns to the module (D-30): exposed, they are mapped under the
  fixed `/<id>` prefix (Spring MVC `PathMatchConfigurer.addPathPrefix`); not exposed, they are removed from every
  `RequestMappingHandlerMapping` and not mapped at all. Host handlers are untouched. `expose.enabled=true` for a module
  that is not `internal`, or a value that is not a boolean, fails startup with TL0003. Exposure on a reactive (WebFlux)
  host fails with the new TL0028: only Spring MVC is served, and D-43's resolver has no reactive counterpart.
  Functional (`RouterFunction`) routes are not module handlers and are not governed. Amended by D-76: a loopback
  module's routes are always mapped, and only a module that is neither internal nor loopback cannot be exposed.
  Amended by D-138 and D-139 (RFC 0003 §2): audience methods are unregistered and re-registered per listed audience
  with `RequestMappingInfo.mutate().paths(...)`, regardless of exposure; contract methods retain this exposure rule.
  The remapping preserves conditions, CORS and API version strategy and fails a clash with TL0048 (R-AUD-02).
- **D-45 Caller URL.** The external group's `base-url` is `remote.url` with trailing `/` removed plus `/<id>`, and
  `lb://<service-id>/<id>` for a service id. TL0003's comparison with Boot's `spring.http.serviceclient.<id>.base-url`
  uses that prefixed value. A contract's `@HttpExchange` paths are relative to it, so the contract carries no module
  prefix; a provider maps the same contract under `/<id>` by D-44.
- **D-46 Security hook.** `ExposedEndpoints` (public, `@Incubating`, a bean whenever a module is internal in a servlet
  host) gives `moduleIds()`, `prefixes()` and `patterns()` (`/<id>/**`), with no Spring Security types.
  `ExposedRequestMatcher` (public, `@Incubating`, a bean only when `spring-security-web` is present) matches a request
  under any exposed prefix and nothing when none is exposed; a host passes it to its own
  `http.securityMatcher(...)`. Topolith registers no `SecurityFilterChain` (INV-4), and `spring-security-web` is an
  optional dependency of `topolith-spring-boot` only (INV-7).
- **D-47 Transaction boundary.** A `BeanPostProcessor` adds an advisor, outermost, to each bean of an internal module
  that implements a contract the module provides; it applies `NOT_SUPPORTED` to calls of that contract's methods for
  every caller, the module's own code included, by suspending the current transaction of each
  `PlatformTransactionManager`. The callee's own `@Transactional` then decides, because the advisor sits in front of
  Spring's transaction interceptor. A call made while a transaction is active increments the Micrometer counter
  `topolith.contract.calls.in.transaction` tagged `module` and `contract` (only when Micrometer and a `MeterRegistry`
  exist). No `PlatformTransactionManager` definition: no advice. A `none` or external module has no advice (INV-2).
  Calls that do not go through the contract interface are not a boundary. Managers are suspended in bean-name order and
  resumed in reverse; a failure while suspending or resuming still resumes the rest and the first failure propagates
  with the others suppressed. A `final` handler class (user class annotated `@Controller`, `@RestController` or `@RequestMapping`, merged) cannot take
  the advice, so such a provider bean of an internal module that implements a provided contract fails startup with
  TL0029 whether or not a `PlatformTransactionManager` exists (amended by D-89), as Spring's own `@Transactional`
  would; an interface-only proxy would hide the class's routes. A `final` non-handler (a lambda, a JDK proxy class)
  gets the interface proxy, and a CGLIB proxy that is already frozen keeps a class-based proxy. The managers are looked
  up on every call, so one created after startup is included.
- **Version endpoint (R-VAL-04).** An exposed module answers `GET /<id>/.topolith/handshake` with its module
  descriptor's `api-version` as the JSON `apiVersion` member (D-200). At readiness the host reads it through each external module's own client
  builder (its base URL, mandatory timeouts and load balancing apply): a major that differs from the host API
  descriptor's is TL0023, an unreachable endpoint, a non-2xx answer or a body that is not `<major>[.-]...` is TL0015.
  Both are warnings, logged once per module; neither fails startup or changes readiness (D-24, D-34). The remote
  reads run asynchronously on one daemon thread started by the ready event, so a provider's timeouts never delay
  readiness; the internal TL0023 comparison stays synchronous. The check, TL0028 and the module prefixes are eager
  under lazy initialization. Exposed modules' prefixes take precedence over a host's own `addPathPrefix` (the module
  configurer is ordered first), and the version endpoint has its own handler mapping ahead of annotated controllers,
  so a module's wildcard route cannot shadow it.

Rationale: owner decisions of 2026-11-25. Source: M2.4.

### D-40 — External client properties

External modules map `remote.url`, `remote.connect-timeout`, and `remote.read-timeout` to the corresponding
`spring.http.serviceclient.<id>.base-url`, `connect-timeout`, and `read-timeout` properties. Timeouts default to
2s and 5s, written for a group only when neither its `spring.http.serviceclient.<id>.*` key nor Boot's global
`spring.http.clients.*` key is set. A Boot-only value overrides the timeout default; conflicting explicitly configured Topolith and Boot
values fail with TL0003 naming both keys, while equal values are accepted. Properties remain refreshable-friendly;
client refresh is deferred to M2.6.

### D-41 — An external module needs a usable client (TL0026)

Startup fails with TL0026, naming the module and where relevant the contract, when an external module has (a) no HTTP
client stack (no spring-web, or no Boot HTTP service-client auto-configuration; add `spring-boot-starter-restclient`),
(b) a contract in its `provides` that cannot be loaded, or (c) a provided contract with no `@HttpExchange` on the type
or a method. D-49 relaxes (c) only for mapped contracts. TL0009 stays Cloud-only (D-42).

### D-42 — Service-id discovery (TL0009)

An external module with `remote.service-id` maps it to `spring.http.serviceclient.<id>.base-url=lb://<service-id>`,
which Spring Cloud Commons' `LoadBalancerRestClientHttpServiceGroupConfigurer` resolves through Spring Cloud
LoadBalancer and any `DiscoveryClient`. The mapping lives in `topolith-spring-boot` and references no Spring Cloud type
(INV-7); `topolith-spring-cloud` has no code yet (M2.6 refresh lands there). An explicit Boot `base-url` that differs
from `lb://<service-id>` fails with TL0003 naming both keys (D-40). When a module sets only a service id and Spring
Cloud LoadBalancer is not on the classpath, startup fails with TL0009 naming the module and
`spring-cloud-starter-loadbalancer`. A URL-only module never needs Cloud.

### D-43 — Contract exceptions across HTTP (M2.3)

- **Declared exceptions.** A declared exception is an unchecked exception whose class, or nearest non-abstract
  superclass, lies in an api package the host knows (`Topology.apiPackages()`, exact packages). Only the top-level
  exception counts, never its cause chain. `ModuleUnavailableException` is always declared.
- **Provider.** A `HandlerExceptionResolver`, placed ahead of `ExceptionHandlerExceptionResolver`, acts only on
  handlers whose bean type lies in an internal module's `package` (subpackages included), and only on a declared
  top-level exception. It answers `application/problem+json` with:
  - `type` set to `urn:topolith:problem:contract-exception`;
  - status from `@ResponseStatus` (default 500; 503 for `ModuleUnavailableException`; a non-error status, which
    TL0027 rejects, falls back to 500);
  - `detail` = the message, except for `ModuleUnavailableException`, whose detail is the fixed message below;
  - properties `exception` (the declared class name) and `module` (the provider id, or the id a
    `ModuleUnavailableException` carries).

  On those handlers it takes precedence over host and controller advices. It declines everything else, and never
  sends an undeclared exception's message. Before writing it drops whatever the handler had buffered (body, content
  type), keeping the other headers. It is registered through the topology import path, only in a servlet
  application with `DispatcherServlet` and at least one internal module.
- **Caller.** An advice at index 0 of each external group's service proxy, added through one
  `RestClientHttpServiceGroupConfigurer` on Topolith's groups only. It rebuilds the named class when the body carries
  Topolith's `type`, the name is a valid, length-capped class name in a caller-known api package, and the class loads
  with `initialize=false` through the contract's class loader, is a public concrete `RuntimeException`, and has a
  public `(String)` (preferred) or no-arg constructor. The HTTP exception is added as suppressed, not as the cause.
  No Java serialization and no Jackson polymorphic typing.
- **`ModuleUnavailableException`.** `io.github.rey5137.topolith.contract.ModuleUnavailableException` in
  `topolith-core` (final, unchecked, carries the module id; not a `TopolithException`, D-28). It is raised, with the
  original exception as cause, for an I/O failure, a timeout, no LoadBalancer instance, a 502/503/504 without a
  Topolith problem, or a propagated one (its `module` checked against the D-27 id pattern). After a read timeout the
  call may have run. Because it is declared and travels on, its message is fixed, `module '<id>' could not be reached
  (<kind>)` with kind `connection failure`, `timeout`, `status 502|503|504`, `no instance` or `unavailable
  downstream`; URLs and downstream bodies stay in the cause, and a provider re-sending one sends only that shape.
- **Other failures** raise an unspecified unchecked exception.
- **TL0027** fails startup, for internal and external modules in every topology, when a contract method declares a
  checked exception or a concrete unchecked exception class in the module's api packages is not public, has neither
  a public `(String)` nor a public no-arg constructor, or carries a `@ResponseStatus` (direct, composed or inherited)
  that is not 4xx or 5xx, which a caller would read as a result. Contracts load with `initialize=false`; api package classes are
  read as class files and never loaded, so an external module's classes stay unloaded (INV-2).
- **Convention.** A declared exception's `(String)` constructor takes the message verbatim. Fields beyond the message,
  the cause chain and the provider's stack trace do not cross (Q-21); a subclass is rebuilt as its declared ancestor.

Rationale: INV-6 without silent fallbacks (INV-4); relaxing later stays compatible (D-27). Source: M2.3 architect
pre-read; owner.

### D-13 — Computed restart status (Q-3)

Mode-related restart pending clears when every requested mode again equals its running mode. A separate wiring change
can still require restart.

### D-14 — Failed client refresh (Q-4)

Validate endpoint settings before swapping a refreshed client. On invalid settings or rebuild failure retain the old
client, log TL0011 and expose the failure through the actuator; in-flight calls finish on the old client.

### D-15 — Service-id refresh (Q-5)

A change from one `remote.service-id` to another rebuilds the client like a URL change.

### D-16 — Resilience deferred (Q-6, Q-8)

Retry, circuit breakers and idempotency declarations are deferred beyond 0.1; only timeouts are mandatory in 0.1.
This amends the retry and circuit-breaker part of D-12 for 0.1.
Amended by D-74: the deferred work is scheduled for 0.1.0 in M7, and until M7 lands only timeouts are mandatory.
Superseded by D-100 through D-105 (R-DESC-05, R-EXT-14, R-EXT-15).

### D-17 — Startup boundary enforcement (Q-7)

Startup also rejects a class of one internal module referencing a non-API class of another; D-4's frozen baseline
applies. This preserves the M3 exit.

### D-18 — Spring test module (Q-9)

Name the Spring test-helper module `topolith-spring-test` to keep Spring imports within the INV-7 boundary.

### D-19 — Descriptor verification deferred (Q-10)

Defer `topolith:verify` for hand-written descriptors beyond 0.1; startup still validates descriptors.

### D-20 — Optional Cloud integration (review 1, 3)

Spring Cloud 2026.0 is used only for discovery and refresh in optional `topolith-spring-cloud`. Without Spring Cloud
on the classpath there is no refresh handling. This amends D-10.

### D-21 — Active dependencies (review 6)

Only internal modules are active for `requires` checks; external modules' dependencies are met remotely.

### D-22 — Version readiness (review 8)

Readiness compares host API descriptor majors with the internal module descriptor or, for external mode, the
provider's version endpoint under its exposed module prefix. A mismatch warns by default.

### D-23 — Missing refresh integration (review 4)

`topolith-spring-boot` detects Spring Cloud context classes by name, without importing them. If they are present and
`topolith-spring-cloud` is absent, it logs warning TL0014 at startup directing the user to add that module for refresh.

### D-24 — Handshake failures (review 5; amended by D-200)

The provider exposes its API version at `/<id>/.topolith/handshake`. If that endpoint is unreachable, returns any
non-2xx response, or returns an oversized or unreadable handshake (including unknown format or wrong module), the host logs warning TL0015 and readiness
remains up.

### D-25 — Packaged startup baseline (review 6)

`TopolithBaseline.generate` writes `META-INF/topolith/baseline/<id>.txt` in the referencing module's descriptor root (D-63) from the frozen
ArchUnit store. Each violation is a line formatted `<referencing class FQN> -> <referenced class FQN>`; blank lines and
lines starting with `#` are ignored. The startup boundary check reads the packaged resource to recognize violations.

### D-26 — Committed slices need named tests (M0 gate)

A criterion's owning slice excuses a missing named test only until that slice is committed. The audit reads committed
slices from every parenthesised group in the commit subjects of the checked-out history (`(Mn.m)`, `(D-n, Mn.m, …)`),
so CI checks out full history; the audit fails on a shallow clone or unreadable history, and a repository with no
commits has no committed slices. A subject that names a slice before it is built fails that slice's untested criteria,
so planning commits name slices outside parentheses. A squash merge whose subject names no slice leaves its criteria
pending.

### D-27 — Descriptor format (M1.1)

Descriptors are UTF-8 `.properties` files. Duplicate keys, unknown keys, a missing required key or a malformed value
fail with TL0013. Lists are comma-separated, with entries trimmed, blank entries dropped and duplicates rejected. A
missing or empty `requires`, `optional` or `provides` means none. Required in both kinds: `format-version=1`, `id`
(must match the file name, `[a-z][a-z0-9]*(-[a-z0-9]+)*`, at most 63 characters), a non-empty `api-packages`, and an
`api-version` with a numeric major. `api-packages` lists exact packages, not their subpackages. `provides` entries lie
in an api package. A module may not list itself, or list one id in both `requires` and `optional`. A module descriptor also requires `package` (M1.3, D-30): a valid
package that is not one of its own `api-packages`. An API descriptor has no `package`, `requires` or `optional` key. The core parser raises TL0013; M1.5 makes startup fail with it. Starting strict
is deliberate: relaxing a rule before 1.0 stays compatible, tightening one breaks hand-written descriptors.

### D-28 — Core failure reporting (M1.1)

`topolith-core` throws the unchecked `TopolithException`, carrying one or more diagnostics (each with a `TopolithCode`
enum value, a description and an action). Validation reports every problem in a stage (parse, then identity, then
graph) and stops after the first stage that fails. Warnings are returned as values and never thrown, and core never
logs. `ModuleUnavailableException` does not extend `TopolithException`.

### D-29 — API declaration and `provides` verification (M1.2)

`@TopolithModule` (`topolith-core`, package `io.github.rey5137.topolith.annotation`, CLASS retention, String-only
members `id`, `api`, `requires`, `optional`) on a package that is in its own `api` list is an **API declaration** and
emits `apis/<id>.properties`; anywhere else it is a **module declaration** and emits `modules/<id>.properties`. An API
declaration may not set `requires` or `optional`, and each of its `api` packages must hold a type in the compilation.
Its `provides` are the public, non-sealed, non-annotation interfaces in the api packages, keeping only the
most-derived ones. A module declaration infers `provides` from the concrete classes under its package that implement
those interfaces. When the api packages come from the classpath, it reads the API declaration from the package-info
class of an api package (CLASS retention, so JARs and class directories alike), fails if there is none or its `id` or
`api` differ, and recomputes the API's `provides` from the classpath types, failing if they differ from the inferred
ones; this does not prove the API artifact carries its descriptor file. When every api package is in the same
compilation (a single-artifact module) it compares in the same way and emits both descriptors. javac's
`Filer.getResource` cannot open JARs, so the descriptor file is not the verification source. An api package holding
both compiled and classpath types, or a classpath declaration, fails as split.
`api-version` comes from the required
processor option `-Atopolith.apiVersion`, and its absence is a compile error citing TL0013. One declaration per
compilation.

Rationale: an `external` or `none` host has only the API descriptor, so it must equal what the module implements
(INV-6, INV-4, P-6). Rejected: every interface as `provides` (an HTTP proxy with no internal bean, a parity break),
processor options in the api pom (test-compile duplicates, stringly typed), generating it in the module build
(the api JAR is already built). Accepted strictness: a consumer-implemented SPI interface or a contract implemented
only by a lambda or `@Bean` fails the build (Q-11; relaxed by D-110).

### D-30 — Module activation (M1.3)

`TopolithAutoConfiguration`, ordered first, imports a non-deferred `TopolithModuleImportSelector`. The selector returns
the internal modules' scan candidates: their `package`, less every known api package, with Boot's `TypeExcludeFilter`
and `AutoConfigurationExcludeFilter` applied. Module descriptors carry a required `package` (format-version 1,
pre-release; API descriptors have none). An auto-configuration is owned by a module if its name is under the module's
package, or if an `AutoConfiguration.imports` file lists it and the imports file or the class (found as a resource,
not loaded) is in the classpath root that holds the module's sole descriptor; two roots naming different modules own
nothing. Module
packages never nest (TL0017). A host component scan covering a non-internal module's package fails with TL0007.
Imported classes get fully qualified default bean names (explicit `@Component("x")` names are kept).

Rationale: classes imported by a selector are parsed before later auto-configurations, so Boot's conditions see module
beans. Rejected: an `ImportBeanDefinitionRegistrar` (its imports are parsed in a second round, after Boot's
`@ConditionalOnMissingBean` checks, which breaks AC-MODE-12), an initializer-registered
`BeanDefinitionRegistryPostProcessor` (it also runs in the Spring Cloud bootstrap context and in no
`ApplicationContextRunner`), package-only ownership (an auto-configuration outside the root would leak), and longest
prefix ownership. This replaces the registrar wording of D-7 and RFC 0001 §3.2.

### D-31 — Mode resolution (M1.3)

A module is known when a module descriptor or an API descriptor carries its id. Each known module declares
`topolith.modules.<id>.mode`, read through `Binder`, trimmed and case-insensitive. A missing or invalid mode is TL0001.
A mode for an id that is not on the classpath is TL0016, or TL0002 when it is `internal`; `internal` for a module known
only through its API descriptor is TL0002. `topolith.standalone=<id>` defaults only that module to `internal` and needs
its module descriptor (TL0002). Topology is resolved once, in the order parse (TL0013), identity (TL0006, TL0017), graph
(TL0008), modes (TL0001, TL0016, TL0002, TL0025), requirements (TL0004), providers (TL0005, TL0022), endpoints
(TL0003, checked by the host after `Topology.resolve`), and cached as the `topolithTopology` bean. TL0004
checks internal modules against `internal` plus `external` modules (D-21). At context refresh, descriptor identity
validation (TL0006 and TL0017) also precedes the module configuration checks in R-CONF-01.

Rejected: inferring the standalone service from the classpath or the artifact name, binding straight to an enum, and
ignoring unknown ids. Known limit: an environment variable drops the hyphens of a map key, so a hyphenated module id
set only by environment variable fails loudly (TL0001 and TL0016). The unknown-id check (TL0003) treats a key equal to a known id with its hyphens removed as known.

### D-32 — Module persistence (M1.4)

Internal modules use the host's JPA and Spring Data JDBC by default.
- **Entities.** Topolith declares `persistenceManagedTypes` from the host's entity-scan or auto-configuration packages
  plus each internal shared-persistence module's `package`, less api packages. It backs off for a host-declared one.
- **Repositories.** A registrar ordered after Boot's repository auto-configuration registers repositories per internal
  module for JPA and JDBC in 0.1, with fully qualified names. It restores Boot's scan of the host's packages when only module registrations
  made Boot back off.
- **Migrations.** They live at `classpath:db/modules/<id>`. A module uses Flyway (scripts named by Flyway's rules, or
  a Java migration in that package) or Liquibase (one master `db.changelog-master.<yaml|yml|xml|json|sql>`), never
  both. Each internal shared-persistence module gets its own non-default runner: a Flyway run with history
  table `flyway_schema_history_<id>`, or a Liquibase run with tables `databasechangelog_<id>` and
  `databasechangeloglock_<id>` (hyphens become underscores; a table name longer than 63 characters is TL0020). Each
  copies only an allow-list of the host's settings for its tool and not the version-selecting ones: for Flyway the
  connection, schema, encoding, placeholder, validation, retry and transaction settings, never target, cherry pick,
  skip, out of order, ignore patterns, callbacks, Java migrations, providers or file naming; for Liquibase the
  DataSource, schemas, tablespace, contexts, label filter and licence settings, never drop, clear checksums, tag,
  rollback testing, parameters or the customizer. The settings come from the host's default runner bean, and from
  `spring.flyway.*` or `spring.liquibase.*` when the host switched its own off. `spring.flyway.enabled=false` and
  `spring.liquibase.enabled=false` switch off only the host's own runner (owner decision, 2026-11-25): module runners
  still run on the default DataSource; a module whose tool is not on the class path, or that has no DataSource, is
  TL0020. Every module runner, of either tool, waits for every host runner (Flyway's, Liquibase's and Boot's SQL-script
  initializers: `spring.sql.init` schema and data scripts, and the Batch, Quartz and Session schemas) and for the
  runners of the modules it requires, whichever their tool, then runs by id. Boot runs every Liquibase before every
  Flyway initializer, so a module run is neither a `SpringLiquibase` nor a `FlywayMigrationInitializer` but a Topolith
  runner that a `DatabaseInitializerDetector` (after Boot's script initializers, before the beans that need the
  database) places after all of them, which also makes JPA wait for it. A module's own Flyway needs a
  `FlywayMigrationInitializer`, or a `Flyway` with `initMethod = "migrate"`; a bare `Flyway` bean is TL0020. When no
  host runner exists, the module runner uses the host's DataSource: a single default candidate, or exactly one
  `@Primary`; several without a primary are TL0020. The
  schema already holds the host's tables, so each Flyway module's history table is baselined at version 0
  so versioned scripts must be above 0 (M20.3, AC-MODE-67). Before migrating, Topolith compares Flyway versions
  and reports every offending module and filename with TL0020. Otherwise a script applied on an empty database
  can be silently skipped on a populated one. The rule applies regardless of history on either DataSource (D-112).
  Repeatables have no version. A module's own runner remains responsible for its scripts.
  Flyway needs `flyway-core`, Liquibase needs `liquibase-core`; a module whose tool's
  classes are missing is TL0020. A host that has `liquibase-core` but no
  changelog of its own must give one or set `spring.liquibase.enabled=false`, or Boot's own check stops startup. The
  host's Flyway locations and Liquibase changelog must not reach a module's files (TL0020): the host's changelog is
  parsed without a database, and a change set under `db/modules/` or from a module artifact, or the host's master file
  found twice or in a module artifact, fails startup. A module that contributes a DataSource runs its own migrations.
- **Pattern A.** A module that contributes an EntityManagerFactory owns its JPA entities and repositories. A module that
  contributes a DataSource owns its JDBC repositories. A module that
  contributes a DataSource owns its migrations (a Flyway, `FlywayMigrationInitializer` or `SpringLiquibase` of its own,
  or TL0020). Its persistence beans, `SpringLiquibase` included, must not be default candidates (TL0019) unless
  the module is the standalone module (the module is then the application).
- **Host packages.** Host auto-configuration and entity-scan packages must not overlap a module package (TL0018),
  whatever the modes, so a host that starts in one topology starts in all of them. The standalone module is exempt
  (owner decision, 2026-11-25): its package may lie under, equal to or above the host's, and Topolith then adds the
  parts the host's scans do not cover (component import deduplicates, managed-type packages are deduplicated and
  repository interfaces that already have a definition are skipped); its migrations still run from
  `db/modules/<id>`. Overlap with any other module still fails.

Rationale: Flyway scans `db/migration` recursively, and Liquibase's `includeAll` does too, so a host with default
settings would run every module JAR's scripts, `none` modules included; a host clean or `dropFirst` must not wipe
module tables, and a host that switches off its own tool must not silently drop module migrations; one shared history table breaks independent versioning and switching a module from
`none` to `internal`; a non-deferred selector lets module beans make Boot's conditions back off. Rejected:
`AutoConfigurationPackages` or `EntityScanPackages` registration, a `ManagedClassNameFilter` alone, one
entity-manager factory per module, module locations added to the host's Flyway, a descriptor key for Pattern A, and
removing leaked repository definitions. This replaces `db/migration/<id>` in R-MODE-04 and RFC 0001 §3.2 and §4.3
step 5. Known limits: Envers repositories in the host are not restored; a module `JavaMigration` bean joins the host's
Flyway history; with lazy initialization the TL0021 check forces entity-manager factories to be created. A host
component scan that covers an internal module registers its beans twice; M3.3 owns that (Q-14).
TL0019 is checked only for an internal module, so a host can start with the module `none` or `external` and fail once
it is `internal`: check a module in internal mode (TL0018 holds in every topology; TL0019 does not).

### D-33 — Internal contract agreement (M1.5)

An internal module whose host API descriptor and module descriptor declare different `provides` sets fails with
TL0022. The diagnostic identifies the module and contracts unique to each side and directs the host to align its API
and implementation JAR versions. This answers Q-12.
Like TL0019 (D-32), it is checked only for an internal module, so a host can start with the module `none` or
`external` and fail once it is `internal`: check a module in internal mode before relying on another topology. It is not
a parity bug for the mode-combination matrix; TL0023 is the external analogue at M2.4.

### D-34 — Version mismatch warning (M1.5)

TL0023 warns once when the application becomes ready if a host API descriptor's major version differs from the
internal module descriptor or remote provider. It neither fails startup nor changes readiness. M2.4 owns remote checks.

### D-35 — Running topology endpoint (M1.5)

The optional, read-only `topolith` actuator endpoint reads the cached topology and returns a `modules` object keyed
by module id, sorted by id, each containing a `mode` field. It is conditional on actuator and endpoint availability.
The fields `restartPending`, `requestedMode`, `reasons` and `refresh` were added later; see D-50. The `refresh.message`
has any `user:password@` removed from URLs it contains. The additive `audiences` section is specified in D-164.

### D-36 — Unregistered repositories fail startup (M1 gate)

A Spring Data repository interface or MyBatis `@Mapper` interface in an internal module's package, or in the host's
auto-configuration packages of a topology with at least one module, that no repository or mapper registration covers
fails startup with TL0024. Registrations are covered however their scanner recorded the interface: constructor argument 0,
a generic constructor argument, or the `factoryBeanObjectType` attribute, as a `Class` or a name. The JPA and JDBC registrations
Topolith makes per module cover their respective repositories. Spring Data enters strict mode with several stores on the class path and
silently skips an interface it cannot assign, and a module's own `@Enable<Store>Repositories` makes Boot's host scan back off, so
without the check an interface can go missing without a message (INV-4). Detection is by class-file metadata and marker
names (`Repository`, `@RepositoryDefinition`, `@NoRepositoryBean`, `@Mapper`); no store library is a dependency, and a host
without Spring Data or MyBatis is unchanged. Interfaces of `none` and `external` modules, and the api packages outside an
internal module, are not scanned, even where the host's auto-configuration package contains them (the standalone module
with mode `none`). An interface is attributed to the most specific package that holds it, so a module under the host's
package is labelled with the module. Member interfaces are skipped, as Spring Data's `considerNestedRepositories=false`
does, and `@Profile` and `@Conditional` on an interface are judged against the application's environment. A hand-built
`MapperFactoryBean` or repository factory bean covers its interface through the `mapperInterface` or
`repositoryInterface` property. There is no setting to silence the check: an interface that is unregistered on purpose
(excluded through `excludeFilters`, or built by hand) is marked with Spring Data's own `@NoRepositoryBean`, which the
scan already skips.

### D-37 — A standalone host hosts only its own module (M1 gate)

When `topolith.standalone=<id>` is set, every other module with a module descriptor must be `external` or `none`; an
`internal` one fails with TL0025 naming both ids. Rejected: inferring the service from the main class or artifact name
(D-31), requiring the application class inside the module's package, and a TL0019-only guard (leaves the TL0018
exemption open).

### D-38 — Default severity per code (M1 gate)

`TopolithCode.defaultSeverity()` is the severity a code has unless a later layer overrides it (P-2 parity relaxed to
`warn`, R-VAL-04 version mismatch warning). `Diagnostic` carries the effective severity. Renamed from `severity()`
before 0.1, because a rename after release breaks callers.

### D-39 — Lowest sufficient format-version (M1 gate)

The processor writes the lowest `format-version` that can express the descriptor. In 0.1 that is always 1. A format bump
then reaches a consumer only when a provider uses a feature of the new format, so consumers need not upgrade before
providers (D-27).

### D-185 — Verify-goal required dependencies (M10.5)

The goal collects every package referenced by the module's compiled classes that is an API package of another
module, using API descriptors (`META-INF/topolith/apis/*.properties`) on the dependency classpath. Each owning
module must appear in the descriptor's `requires` or `optional`. Each missing owner fails with TL0066 naming
`requires` and the missing module id. Extra `requires` or `optional` entries without class references pass.

If the descriptor root's `package-info.class` carries `@TopolithModule`, read its CLASS-retained annotation from
bytecode and require its `requires` to equal the descriptor's `requires`. A difference fails with TL0066 naming
`requires`. A hand-written descriptor needs no annotation. Owner decision, 2026-12-01; AC-BUILD-21, AC-BUILD-22.

### D-186 — Generated descriptor snapshot (M10.3)

Generated initialization registers an immutable `RecordedDescriptors` singleton beside `RecordedTopology`.
It holds each module and API descriptor's canonical content keyed by its original source, the import ownership
map keyed by class name, and the D-128 listed sets for internal and loopback modules. Descriptor metadata remains
available for topology validation in every mode; a `none` or `external` module's declaration is never read and gets no
listed-set entry.
A matching `@TopolithModule` with empty `provides` generates an empty set; an absent or differently named declaration
fails AOT processing with TL0064. Canonical content uses the existing descriptor writer without changing its format.

At runtime, the generated `RecordedTopology` singleton selects the AOT path, including on the JVM, and requires its
companion `RecordedDescriptors` singleton; its absence fails with TL0063 and requests an AOT rebuild. Resolution parses
the recorded descriptor content in memory and uses the recorded listed sets without descriptor scanning or declaration
reads. Root ownership is rebuilt from runtime URLs by looking up each recorded module's descriptor by its known name;
build-time roots are not portable to packaged JVM hosts or native images. The usual listed-contract checks and
ownership consumers use that resolution unchanged.

On a JVM AOT host (`!NativeDetector.inNativeImage()`), startup also looks up module and API descriptor resources by
known id: recorded ids and ids named in runtime module settings or standalone configuration. Their presence and listed
audiences are compared with `RecordedTopology`, alongside the runtime topology settings; any drift fails with TL0063
naming the module, recorded value and runtime value. For a module that is not `none`, the content of its module and
API descriptors (every key the descriptor writer emits, such as `api-version`, `provides`, `requires` and `idempotent`)
is also compared with the snapshot, so a swapped or duplicated JAR whose descriptor differs fails with TL0063 instead
of running on the recorded values (D-188). These lookups never enumerate descriptor directories, read
`package-info.class`, or recompute listed sets. A native image uses only the generated snapshot for descriptor
membership and listed-audience drift checks. Owner review decision, 2026-12-01; amended by D-188; AC-AOT-02,
AC-AOT-07, AC-AOT-08.

The class-only audience consistency checks run in AOT processing before snapshot generation, including TL0050 and
TL0060, independently of active beans. A generated host skips their module class scan while keeping runtime handler
ownership, route classification and TL0061 warnings. Contract-exception validation also runs before recording the
fixed topology, without repeating the API class scan at AOT runtime. The optional JPA entity check generates each
internal module's entity names and compares them with runtime factory metamodels, preserving TL0007 and TL0021
without package scanning. A missing module package directory contributes no audience declarations; consistency
checks still compare that empty set with the descriptor. Every non-`none` module contributes native resource hints
for `db/modules/<id>/**`, covering Flyway scripts and Liquibase changelogs at their fixed module locations.
A `none` module contributes no entity names or migration resource hints. M10.6e; owner-approved native defect scope.

### D-187 — Pre-generated contract proxies (M10.6d)

An AOT-only adapter predicts `ContractTransactionBoundary` proxies after Spring's existing prediction chain,
including `ByValue.Processor`, so Spring generates CGLIB classes and registers JDK proxy interface hints at build
time. Prediction uses the runtime interfaces, advisors and class-proxy rule. The boundary's JVM registration,
ordering and proxy strategy are unchanged; the adapter contributes no runtime advice. A `none` module contributes
neither contract proxy classes nor hints (INV-2).

Concrete inner contract providers, including constructor arguments, are supported. Their prediction starts from
Spring's `RegisteredBean` type rather than looking up an inner name as a top-level bean; inferred module ownership
determines the boundary proxy. Spring's named-bean prediction chain requires top-level definitions, so inner
providers use their supplied concrete type directly.

Prediction cannot inspect an existing `Advised` bean's frozen state. Both processors conservatively pre-generate the
outer proxy that a frozen bean could require; an unfrozen bean still receives the advisors on its existing proxy.
Extra generated classes are harmless. The existing proxy's class is also available from its creating processor.

Interface-returning factories remain a native limit for the boundary: prediction cannot know the concrete
class's final/handler status, and generated definitions can lose the factory's module ownership (TL0044).
Declare the concrete provider type for boundary pre-generation. Resolving general AOT factory ownership is outside
this decision; the boundary does not change runtime proxy policy to compensate.

Amended (M10 gate, owner): in a native image, such a provider that would take the boundary's class proxy now fails
startup with TL0067 naming the bean, before the proxy is created, instead of Spring's raw CGLIB runtime-enhancement
error (INV-4). The check reads the bean definition's declared type, an interface for these factories, and runs only
in a native image: AOT processing cannot tell a native build from a JVM AOT build, and a JVM AOT host still creates
the class proxy at runtime, so its behaviour is unchanged. An interface-only proxy (a final non-handler provider) is
covered by the contract's JDK proxy hint and is not checked (AC-AOT-17).

`ByValue.Processor` uses the declared interface type at AOT runtime when the bean has no existing `Advised` proxy,
with JDK proxy hints for those interfaces. A plain JVM may instead choose a class proxy from the concrete factory
result. This is an INV-6 parity note: callers use the contract interface, and contract behavior is unchanged.

This supports non-final class-based contract providers and frozen CGLIB wrappers in native images without runtime
CGLIB generation. Final handler providers remain unsupported and fail with TL0029 (D-89); changing a factory's
declared type or the proxy chain requires an AOT rebuild. Owner decision, 2026-12-01; R-AOT-02, AC-AOT-15.

### D-188 — AOT-recorded wiring and the internal seam (M10 gate)

1. Every value Topolith uses at AOT processing time to decide imports or write generated bean definitions is recorded
   in `RecordedTopology` and drift-checked with TL0063. Beyond D-170 that is each configured audience's source path,
   which audiences have `gateway.enabled`, the served `(module, client prefix)` gateway pairs, and each external or
   loopback module's `remote.http-interface` mappings. An audience path is recorded even when only `none` modules
   declare the audience: it is host-wide configuration that decides the audience matcher import and definitions, not
   a module contribution, so INV-2 is unaffected. A `none` module's id never appears among the gateway pairs or
   mappings.
2. AOT-generated host code may reference `spring.boot.internal.Recorded*`. Those records are a contract with generated
   code only: their constructors may change in any version, because generated code is regenerated on every build, and
   host code must not reference them. AC-BUILD-17 exempts Spring AOT generated classes. There is no package move.
3. On a JVM AOT host, the runtime descriptor content of every module that is not `none` is compared with the
   generated snapshot, not only descriptor presence and listed audiences; a difference fails with TL0063 (D-186).

This amends D-109, D-170, D-186 and AC-BUILD-17. **Why:** generated definitions fix wiring at build time (INV-9), so
anything they bake in must be guarded or it drifts silently (INV-4). A host built with
`topolith.audiences.partner.path=/partner` and started with `/p2` would otherwise serve `/p2` while its security
matcher still matched `/partner`; a remapped HTTP interface would keep the old client proxy while resilience and
idempotency policies keyed by the new name stopped applying. **Alternative that lost:** moving the records to a public
`spring.boot.aot` package. It adds a public surface just for generated code and gives no stronger guarantee. Owner
decision, M10 gate; R-AOT-01, R-AOT-02, AC-AOT-01, AC-AOT-02, AC-BUILD-17.

### D-189 — Test-time event publication parity (M11.2)

TL0070 is a test-time by-value check at publication, not a processor or startup check. In a Spring TestContext,
each event an `internal` module publishes is round-tripped as JSON at publication with the Boot `JsonMapper` bean,
the mapper every event transport's payload codec must also use. A value that does not survive fails the test with
an `AssertionError` carrying TL0070; `topolith.test.parity=warn` downgrades it to a TL0045 log and delivers the
original (D-119). Copy delivery and post-publish mutation detection stay with M11.3 (D-183).

A test-only synchronous `ApplicationEvent` listener is installed by the same customizer as the D-119 proxy,
before Modulith or transactional listeners queue delivery. It checks declared `ApplicationEvent` instances and
wrapped payloads, using only the `publishes` of resolved `internal`
modules, never a classpath scan for `@TopolithEvent` (INV-2). It uses the `ByValueSerializer`/`ByValueJson` path with
the host mapper: write/read failures and a copy that serializes differently violate parity. Diagnostics name the
publisher, event type and first differing JSON path, never the value. Failures are recorded by `ByValueRecorder`
so a publisher cannot swallow them (D-79); warnings occur once per event type and path. `ApplicationContextRunner`
contexts opt in through `byValue()` (D-119). An internal publisher with no mapper fails context loading with
`IllegalStateException`. The processor enforces TL0068 and TL0069 only; production startup does not check TL0070.

Rationale: a type check without a value cannot prove a round trip, and the processor cannot see Jackson config.
One shared mapper makes a passing check mean external delivery keeps the same value. Known gap: only events some
test publishes are checked, as for contracts. D-208 applies the D-56 list to event components.

AOT event metadata is retained in the canonical descriptor content in `RecordedDescriptors` (D-186, D-188);
hint generation selects event types using the recorded module modes. No additional host setting is baked in.
Source: M11.2, 2026-12-02; owner. AC-EVT-05, AC-EVT-06, AC-AOT-16.

### D-190 — Event transport contract (M11.3)

`EventTransport.send(String destination, Envelope envelope)` returns `CompletionStage<Void>`, completing once the
broker accepts. It runs after commit on the externalizer thread, outside a transaction, concurrently and again on
resubmission; throws and failed stages both leave the publication failed. Completion must be bounded.
`supportsInbound()` is read once during startup validation, without contacting the broker, before any subscription.
`subscribe(Subscription subscription, Consumer<Envelope> inbound)` returns an idempotently closeable handle.
Topolith subscribes during `SmartLifecycle.start`, after singletons and before the web server, and closes every
handle on stop. Consumer threads invoke the callback, which returns only after the local REQUIRES_NEW inbound
transaction commits. Throws mean no acknowledgement and require redelivery. Unsupported subscription is a TL0077
backstop; the normal TL0077 check uses the capability in the TL0072/TL0073/TL0076 startup validation pass.

The public nested `@Incubating` records are `Envelope(String eventType, String publisherModule, String payload,
Map<String,String> headers)` and `Subscription(String eventType, String destination, String listeningModule,
String application)`. Envelope fields are non-null and headers are copied immutably. Subscription's consumer group
is `application + "." + listeningModule`. No broker, Jackson or Modulith type enters the SPI. Payload is a JSON
string from the Boot mapper (D-189); adapters never re-serialize it. Destinations are separate from envelopes;
future metadata uses `topolith-`-prefixed headers. Event types and default destinations use the descriptor's Java
binary class name, including `$` for nested types. Subscriptions and deserialization types come only from resolved
internal/loopback modules' `listens`, never a classpath scan. In-memory delivery uses its own executor.
Source: M11.3, 2026-12-02; owner. AC-EVT-18..23, AC-EVT-32, AC-EVT-33.

### D-191 — Event context captured at publication (M11.3)

Capture D-90's encoded string headers on the publishing thread at publication, along with the serialized payload.
Keep that envelope with the publication so an externalizer thread and every resubmission send the same context.
An outbound-only Spring event carries the envelope as its payload, allowing M11.4's persistent registry to store
the serializable envelope instead of reading thread context at send time. Internal and loopback placement tests
assert the same restored context.
Source: M11.3, 2026-12-02; owner (G1). AC-EVT-15, AC-EVT-18, AC-EVT-32.

### D-192 — Module-scoped inbound copies (M11.3)

The inbound ApplicationEvent carries its listening module. The D-177 decorator delivers it only to that module's
listeners: two subscribing modules each receive exactly one copy per delivery; an internal listener does not see
the inbound copy intended for a loopback listener of the same type.
Source: M11.3, 2026-12-02; owner (G2). AC-EVT-11, AC-EVT-12.

### D-193 — Named event subscribers (M11.3)

When any subscription exists, blank `spring.application.name` fails startup with TL0079 naming the listening
module and the property. No subscription means no application-name requirement.
Source: M11.3, 2026-12-02; owner (G3). AC-EVT-33.

### D-194 — Deterministic in-memory event delivery (M11.3)

The explicitly registered `InMemoryEventTransport` is also a test-only outbound listener. It captures the envelope
from D-191 and schedules sends after commit on its own executor; production externalization remains M11.4.
Only the selected transport consumes that outbound event; its source identifies the selected instance, and an
internal event field holds the resolved destination separately from the registry's envelope payload.
`hold()` queues accepted envelopes; `release(reverse, copies)` releases the current batch in either order with a
positive copy count. Duplicate sends remain independent publications. Successful deliveries leave the queue;
consumer failures are retained per subscription and copy, so healthy subscriptions continue and successful
deliveries are not repeated on retry. New sends never release failed deliveries. Failures await explicit release
and are surfaced by the completion stage and bounded `awaitIdle(Duration)` method. Each subscription gets its own copy
through the real inbound.
Closing the transport is idempotent, clears pending work and shuts down its executor. The test opt-in is the existing
by-value test context marker; an explicit transport never activates itself or hides another candidate (INV-4).
Event mutation tracking retains the host mapper used for its original snapshot, independently of the RPC codec.
Source: M11.3, 2026-12-02; implementation choice within the approved test transport. AC-EVT-15, AC-EVT-21, AC-EVT-22.

### D-195 — Listener-scoped asynchronous event context (M11.3)

Listener adapters retain delivery metadata separately from the event passed to Spring argument resolution and SpEL
conditions. Ordinary application events retain their original identity and type. Transactional listener factories
and adapters load only behind the optional `spring-tx` classpath condition.
For an asynchronous event listener, paired advice immediately before and after Spring's async advice captures D-90
context in the invocation and restores it on the listener thread. Executor beans retain their original types;
unrelated executor tasks and asynchronous methods receive no Topolith context propagation. This also supports
named async executors without replacing the host's executor selection.
Source: M11.3 review round 1, 2026-12-02; implementation choice preserving AC-EVT-11, AC-EVT-15 and INV-7.

### D-196 — Kafka inbound retries without exhaustion (M11.4)

Kafka containers use record acknowledgment, explicitly disable consumer auto-commit, and retry every inbound
exception with a one-second unbounded backoff. Spring Kafka's finite default error-handler backoff eventually
recovers a record and advances its offset; that would lose an event whose inbound transaction has never committed.
There is no automatic dead-letter destination. An operator must repair a permanently failing message or handler;
that partition remains blocked until the inbound succeeds. The Testcontainers failure lasts beyond the default
retry budget and checks the group's offset before and after the real inbound transaction commits.

Broker adapters carry event identity in `topolith-event-type` and `topolith-publisher-module` headers. Captured
context entries use `topolith-context-` plus the URL-safe Base64 encoding of their UTF-8 keys, keeping arbitrary
context names (including reserved metadata names) reversible. The payload JSON string remains unchanged.

The optional events module may use the `spring.boot.internal` event externalization seam (R-BUILD-02). A host
configuration replaces the generated configuration only after explicit composition validation; multiple host
configurations fail with TL0075. A host configuration is never silently preferred over another provider. Composed non-envelope events retain
the host's single `EventExternalizationTransport`; Topolith envelopes use the selected `EventTransport`.
The composed host-event listener remains active even when Topolith has no active publisher.
The persistent-registry requirement also fails with TL0074 when Modulith itself is absent.

Kafka shares one container per destination and consumer group, dispatching records by `topolith-event-type`.
AMQP shares one queue listener per destination, host and module across event types (D-205). Closing one
subscription leaves the other event types active; closing the last subscription stops the container.
On a shared destination, an event type absent from a module's subscriptions is acknowledged and skipped with a
debug log, without invoking inbound. A failing subscribed event retains the broker's redelivery behavior.

Source: M11.4 carried Kafka retry requirement, 2026-12-02.

## Open questions

| Id | Status | Question |
|---|---|---|
| Q-3 | Answered (D-13) | If a refreshed mode returns to its running value, when is restart-pending status cleared? |
| Q-4 | Answered (D-14) | How should refresh handle invalid endpoints or failed rebuilds, including in-flight calls? |
| Q-5 | Answered (D-15) | How should changing one `remote.service-id` to another on refresh affect the running client? |
| Q-6 | Answered (D-16; superseded by D-101, D-102, D-105) | Which retry and circuit-breaker policies and defaults apply in 0.1? |
| Q-7 | Answered (D-17) | Does M3 require detecting internal cross-module access at startup? |
| Q-8 | Answered (D-16; superseded by D-100) | How is a contract call declared or determined to be idempotent for retry? |
| Q-9 | Answered (D-18) | How can Spring-based test helpers satisfy INV-7's Spring import restriction? |
| Q-10 | Answered (D-19) | Which slice owns the Maven plugin's hand-written descriptor verification goal? |
| Q-11 | Answered (D-110) | Should `@TopolithModule` gain an explicit `provides` attribute for consumer-implemented SPI interfaces and lambda-only contracts, which D-29 rejects? |
| Q-12 | Answered (D-33) | Should startup fail when a host's API JAR `provides` differs from the module descriptor (M1.5)? |
| Q-13 | Answered (D-111) | How can Topolith detect its own auto-configuration being excluded while a module is internal? Management imports and the ignored `spring.factories` key are covered by D-61. |
| Q-14 | Closed (D-60) | Should Topolith handle general bean replacement (a module's default-candidate `JdbcTemplate`, `ObjectMapper`) and a host scan that covers an internal module, which registers its beans twice (M3.3)? |
| Q-15 | Answered (D-32) | Should Liquibase be supported for module migrations (it has one master changelog with explicit includes)? |
| Q-16 | Answered (D-112) | Should Topolith run a Pattern A module's migrations on the module's own DataSource? |
| Q-17 | Answered (D-113) | Spring Data JDBC is registered per module in 0.1. Should Topolith register R2DBC, MongoDB and MyBatis per module? They stay at TL0024 in 0.1. |
| Q-18 | Answered (D-114) | A host's `mybatis.mapper-locations` (for example `classpath*:mapper/**/*.xml`) can load a `none` module's mappers (INV-2); should it be a check like TL0020's host-location check? |
| Q-19 | Answered (D-115) | A module with no contracts (listener-only, jobs) still has to declare an api package (`@TopolithModule.api()` is required and `api-packages` is non-empty); should that be relaxed (compatible later, D-27)? |
| Q-20 | Closed (D-59) | `Topology` is an injectable public bean, so business code could branch on a module's mode (INV-1, INV-6); should M3.3 add an ArchUnit rule forbidding module code from depending on `topolith-core` (only the `annotation` and `contract` packages allowed, D-43)? |
| Q-21 | Answered (D-116) | Should a contract support checked exceptions (TL0027 rejects them) or carry exception payload beyond the message (fields, cause chain) across HTTP (D-43)? |
| Q-22 | Answered (D-117) | Should a 404, 405 or 415, or a 401 or 403, without a Topolith problem become `ModuleUnavailableException` rather than an unspecified exception, and should a fixed JDK list (`IllegalArgumentException`, `IllegalStateException`, `UnsupportedOperationException`) count as declared (D-43)? |
| Q-23 | Answered (D-104) | Should a refresh rebuild a group's Spring Cloud CircuitBreaker and retry settings (D-12, D-51), or stay restart-only? |
| Q-24 | Answered (D-118) | The remote version check's TL0015/TL0023 can be logged after a test method starts, or after its cached context closes, so a test that asserts on those log lines in external mode races. Does a test need a supported wait (a spring-test call over a boot `@Incubating` method), or is a per-context log assertion enough? |
| Q-25 | Answered (D-79): no | Should the by-value proxy also fail a caller that changes its own copy of a result (D-79)? In internal mode without the proxy that change reaches the provider's object, which matters only when the provider kept it; failing it would also fail code that is correct in every mode. |
| Q-26 | Answered (D-119) | The by-value proxy is opt-in in 0.1.0 (D-79), while P-2 says parity is on unless explicitly relaxed to `warn`. Should parity follow a P-4-style ratchet (opt-in in 0.1, then default `warn`, then default `fail`), and how is P-2's `warn` release valve specified (key, scope, what a `warn` run logs)? |
| Q-27 | Answered (D-120) | Loopback checks contract-call parity only (R-MODE-06). Once mode-aware events land (RFC 0001 §7, 0.3), should a loopback module's cross-module events go through the adapter, or fail as "would be lost", as for an external module? |
| Q-28 | Answered (D-121) | Token relay carries only an `AbstractOAuth2TokenAuthenticationToken`'s bearer token (D-93, D-95). Should it also relay the access token of an OAuth2 login session (`OAuth2AuthenticationToken`, through the authorized client), and should a loopback host whose security cannot authenticate a relayed token get a startup warning rather than a documented gap? |
| Q-29 | Answered (D-122) | Context propagation covers listed MDC keys and one tenant (D-90, D-91). Should it carry more, for example values held by Micrometer context-propagation `ThreadLocalAccessor`s or W3C baggage without a tracer, and with what string mapping? |
| Q-30 | Answered (D-123) | Micrometer's meter handler adds an `error` tag from the thrown exception's class, which differs between modes for a declared exception's subclass outside the api packages and for an undeclared exception (D-87). Should Topolith make that tag match too (for example by recording the declared class), or is its own `exception` key the parity contract? |
| Q-31 | Answered (D-124) | In 0.1 `Resilience4JCircuitBreakerFactory` is the only supported `CircuitBreakerFactory` implementation, wired through a package-private adapter in `topolith-spring-cloud` (D-105). When a second implementation is added, should the adapter remain internal or become a public `@Incubating` SPI (and should a host with multiple factories be able to select one by bean name)? |
| Q-32 | Answered (D-125) | Should Topolith register routes for a contract listed in a module declaration's `provides` (a `@Bean`-provided contract), from its `@HttpExchange`, through Spring's mapping rules and registry-based handler ownership, rather than fail with TL0044 when the module is loopback or exposed (D-110)? |
| Q-33 | Answered (D-126) | An inferred contract implemented only by a non-handler `@Service` in an exposed or loopback module has no route, and nothing fails at startup; the caller sees D-117's `status 404` at call time. Should startup check that every provided contract method has a module route? |
| Q-34 | Answered (D-138..D-146, RFC 0003) | How should a module serve gateway-facing routes for several gateways? Sketch: an audience (`@Audience("mobile")` on a module's controller class or package) whose routes a host maps only when it lists the audience (`topolith.audiences.<name>.path`) and the module runs in that process; unknown, unserved or overlapping audiences and paths fail startup; audience routes ignore `Topolith-*` headers and never return a Topolith problem. An `AudienceGuard` in a gateway module validates requests (method, path, headers, principal; no body) and decorates responses (headers always; a JSON body rewrite only when declared with media types and a size limit), run as a Spring Cloud Gateway Server MVC filter or a servlet filter wherever the gateway module is internal; reactive gateways host no Topolith module (TL0028). An audience artifact carries `AudienceAdvice` (envelope, error shape, mapping of `ModuleUnavailableException` and undeclared exceptions) applied at the source in every host serving the audience. Open: names, forced module id in the path, per-host module subsets, OpenAPI groups, gateway route generation, gateway-to-service trust (JWT pass-through preferred). Naming follows D-127 |
| Q-35 | Answered (D-208) | Should R-ARCH-02's D-56 list also apply to `@TopolithEvent` component types? |
| Q-36 | Open (TL0094 unchanged; adopt step 3 covers it, D-277) | Should TL0094 match only the host's Boot application configuration? |

TL0094's `?onfig/application*` and `application-*.*` patterns also match `config/applicationContext.xml` and
`application-context.xml`, which Boot does not load as configuration. They miss a host's custom
`spring.config.name`.

### D-197 — Supported Modulith line (M11.5)

The supported Modulith line is the one Topolith's Spring Boot baseline (4.2) manages, today 2.2.x.
Cloud Stream's persistent-registry AC-EVT-28 and AC-EVT-29 tests run against that managed version. A test matrix
is added when a second Boot/Modulith line is supported.
Source: owner, 2026-12-02.

### D-198 — Cloud Stream transport and shared envelope codec (M11.5)

The optional Cloud Stream adapter contributes an `EventTransport` candidate named `topolithStreamEventTransport`.
The existing Modulith externalizer routes Topolith envelopes through the selected transport; the Cloud Stream
adapter adds no host `EventExternalizationTransport` bean. Non-Topolith events retain the host's transport.
The adapter auto-configuration runs after both function and binding-service configuration so its conditional
transport bean is available with the real binder as well as the test binder.
The existing envelope header encoding is shared through `spring.boot.internal.EnvelopeHeaders`, preserving the
Kafka and AMQP wire format without a production dependency on Modulith or the events module in the cloud module.
This internal seam adds no method to D-190's SPI.

Subscriptions register typed `Consumer<Message<String>>` functions and bind them with `BindingService` during
`SmartLifecycle.start`; the accepted test-binder spike established that late binding works. The internal
`EventSubscriptionLifecycle` barrier activates bindings only after `EventTransportRuntime` registers every callback.
D-190's signatures remain unchanged. Each destination and consumer group has one consumer, dispatched by
`topolith-event-type`. Closing the last subscription removes its binding and properties; restarting resolves current
callbacks. A closed callback can be replaced while other types keep the shared binding open; each delivery
captures its callbacks before decoding so replacement cannot turn an old racing delivery into a success.
Unsupported inbound activation carries the failing subscription into TL0077, including its destination and group.
Only a present, valid unsubscribed type is acknowledged without invoking a subscriber; missing
required envelope metadata fails delivery. Both generated binding directions copy the destination's configured
binder, falling back to Cloud Stream's default only when the destination has no explicit binder.

Supported binders are Kafka, RabbitMQ and the synchronous test binder (owner, 2026-12-02).
Each functional consumer retries a failed inbound
transaction indefinitely with the binding's configured initial backoff, without returning to the binder for finite
retry exhaustion/recovery. Closing a subscription marks its callback closed and wakes retry backoff before
unbinding; only then may callbacks be removed. Closed callbacks remain as rejected subscriptions while other
types share the binding. Captured consumers check closure before dispatch and after callback completion, so
racing or retrying deliveries fail without acknowledgment and the retry loop exits promptly. Kafka bindings disable DLQ
and binder retries and select a private native
`DefaultErrorHandler` with unbounded backoff, all exceptions retryable, `ackAfterHandle=false` and
`commitRecovered=false`. This backstop also prevents recovery if shutdown interrupts the functional retry.
It does not replace a host error handler or customize host bindings. The test binder exercises more failures
than its default retry budget, with no acknowledgement or subsequent delivery before commit. Other binders fail
before binding with TL0077 for inbound subscriptions or TL0080 for output preparation (D-199), because their broker
acceptance and redelivery policies have not been verified. Kafka and RabbitMQ binder jars remain optional to the host;
the binder jars are test-scoped in Topolith. The Kafka tests
use the BOM-managed Kafka binder 5.1.0 against Kafka 3.9.1 in Testcontainers.
`CloudStreamKafkaBinderTest` proves that a broker-rejected oversized record fails its JDBC publication, raising
the topic limit permits resubmission, and more than the default retry budget leaves the group offset unchanged
until the inbound transaction commits. A normally fatal native `ClassCastException` is also redelivered beyond
the default retry budget by the installed handler without committing the offset. Two event types share one
topic/group and both reach local listeners.

The externalizer invokes `StreamBridge.send` synchronously on its listener thread after commit, returning a
completed or failed stage. The internal lifecycle barrier eagerly creates Topolith's output channels and producer
bindings for its internal publishers before delivery begins, including hosts without inbound subscriptions.
Repeated preparation reuses these bindings. A first send also prepares its output under the same lock, so Modulith
can republish outstanding publications before lifecycle startup. No Topolith-owned sender or deadline threads are started.
Generated bindings inherit `spring.cloud.stream.default` settings before destination, group and binder overrides.
Topolith owns distinct output bindings for its destinations. Kafka's native producer timeouts bound the send:
`sync=true`, `sendTimeoutExpression=30000`, `acks=all`, `max.block.ms=30000`, `delivery.timeout.ms=30000`,
`request.timeout.ms=15000` and `linger.ms=0`. Producer error channels are disabled so synchronous failures
propagate to Modulith. These output bindings use Cloud Stream encoding with Kafka byte-array serializers,
avoiding Boot's string serializer default after the binder converts the unchanged JSON to bytes. Host bindings
are not modified. The test binder accepts synchronously and has no remote broker confirmation.
A broker rejection fails the persistent publication and resubmission sends it again; the real Kafka binder test
measures rejection within the configured bound. Transport closure immediately rejects subsequent sends without
invoking the binder, then removes its output bindings and channels. Payload JSON is passed unchanged; only
envelope metadata uses the shared `topolith-` headers. Kafka property access has conditional native reflection hints.
RabbitMQ outbound waits for correlated publisher confirms; a negative confirm, broker failure or confirmation timeout
fails the publication. As with the native AMQP adapter, confirms alone determine acceptance: mandatory publishing
and returned-message gating are disabled. An unroutable message is accepted and may be dropped by the broker
(owner, 2026-12-02). Topolith's own output bindings use bounded native confirmation timeouts on the externalizer's
listener thread. The host's Rabbit connection factory must enable correlated publisher confirms (with Boot,
`spring.rabbitmq.publisher-confirm-type=correlated`); output preparation fails with TL0080 otherwise (D-199).
Topolith configures the handler obtained from its own returned producer binding, after the binder applies the
host's customizers. It registers no global producer customizer and leaves host bindings alone. Native reflection
hints cover that binding endpoint and the handler's cached timeout.
The owned Rabbit producer enables its error channel so the binder initializes correlated confirmation data.
RabbitMQ inbound uses a durable `<destination>.<application>.<listeningModule>` queue per destination/group.
It disables automatic DLQ binding and republishing, enables rejected-message requeueing and retries failed inbound
transactions with backoff without exhaustion. Acknowledgement follows inbound transaction commit; valid unsubscribed
types are acknowledged and skipped, and missing event-type metadata fails delivery. Closure follows the Kafka rules.
Rabbit binder retries are disabled (`maxAttempts=1`): its exhausted retry recoverer rejects without requeueing.
Instead the functional consumer also retries malformed envelope metadata indefinitely with the configured initial
backoff. Shutdown wakes that retry and lets the binder requeue the still-unacknowledged delivery.
`CloudStreamRabbitBinderTest` uses binder 5.1.0 and RabbitMQ 3.12.14 in Testcontainers, proving broker-nack
failure and successful resubmission after draining a full `reject-publish` queue, acceptance of unroutable messages,
transaction retry beyond the default budget, shared-type dispatch, context
restoration, durable queues, acknowledgment only after commit, and malformed-message requeue on shutdown.
Both real binders must support AOT processing with Topolith events active, including binder child contexts.
`CloudStreamBinderAotTest` compiles and runs the generated initializer of a full auto-configured host with both
binders on the classpath, selects Kafka and RabbitMQ in turn, and asserts its transport, prepared producer binding
and registry-backed publication round trip against the real broker. It also repeats the existing generated-host
round trips with the binder jars present and runs a composed-host externalization round trip without active
Topolith publishers.
The round trip reproduced premature event-runtime creation by Modulith's configuration post-processor before
the AOT host's topology singleton existed. The runtime factory now resolves the recorded topology through the
existing resolver before constructing the runtime, rather than requiring an already-created topology bean.
The Modulith configuration post-processor also tolerates definitions already removed during AOT processing.
It removes a disabled externalizer only when the sole configuration is exactly Topolith's configuration; a composed
host configuration surviving AOT retains its externalizer.
Source: owner, 2026-12-02 (RabbitMQ support and binder AOT requirements).
Source: M11.5, 2026-12-02; implementation choices within the approved adapter scope. AC-EVT-28, AC-EVT-29, AC-EVT-36.

### D-199 — Outbound preparation failure is TL0080 (M11.5)

An event transport that cannot prepare its outbound destination raises TL0080 with failure severity. The diagnostic
names the publisher module, destination and selected binder, and gives the corrective action. This includes an
unsupported Cloud Stream binder and RabbitMQ without correlated publisher confirms. Both lifecycle preparation
and preparation on the first send use this diagnostic. D-190's SPI signatures remain unchanged.
Source: owner, 2026-12-02. R-EVT-04, R-EVT-05, AC-EVT-28, INV-10.

### D-200 — The module handshake (M11.6)

`GET /<id>/.topolith/handshake` replaces the former API-version endpoint, without an alias. Only exposed internal
or loopback modules serve it, under `ExposedEndpoints` and the highest-precedence router mapping. The body is
`application/json`, at most 256 KiB, written with Boot's `JsonWriter` and read directly with `BasicJsonParser`.
Format 1 members are `formatVersion` (1), `module`, `apiVersion`, and `events`. `events.transport` is null without a
selected transport, otherwise `{}` reserved for later members. `externalized` is the module's descriptor `publishes`,
each `{type, destination, broker}`, empty without a transport. Build it once at refresh from `resolution.exposed()`
and descriptors, using the externalizer's destination resolver. Readers ignore unknown members; later members are
optional; breaking changes raise `formatVersion`. The reported module must equal the requested id.

The abstract `EventTransport.broker(String destination)` reports the broker family per destination: `kafka`, `amqp`
or `in-memory`. Equal tokens mean the same transport, regardless of bean name or adapter. Kafka and AMQP adapters
return constants; Cloud Stream resolves the binder for that destination (Kafka, RabbitMQ or test binder).
One host may mix brokers across destinations because Cloud Stream selects a binder per destination. This
owner-approved refinement replaces the initially proposed host-wide `broker()` and transport-level broker member.
D-198's shared envelope codec and D-205's shared exchange and queue names give interoperability between the native and
Cloud Stream adapters of the same broker family; AC-EVT-39 tests both directions on Kafka and RabbitMQ.

A listener's host reads each external module whose contracts or listened events it uses. Events-only modules get a
client from `remote.*`, with R-EXT-03 timeouts and authentication hooks. Failed, non-2xx, unreadable, oversized,
unknown-format or wrong-module reads log TL0015 alone. Otherwise TL0078 logs once per (module, event) for the
context's lifetime when transport is null, type is missing, the entry's broker differs from this host's
`broker(subscriptionDestination)`, or the destination differs. Neither warning changes startup or readiness.
D-118's asynchronous checks and close guard cover TL0078 too. A `none` module adds no route, event or listener check.

One request provides one failure path and an extensible document without a JSON dependency or reflection hints.
Destination mismatch causes silent loss; broker family determines delivery, while bean names are local and the
adapters of one family interoperate (D-205). The handshake discloses event types, destinations and broker families; edge gateways should not route
`/*/.topolith/**`. Amends D-22, D-24, D-181 and D-190. Widening TL0015 and TL0078 is safe under INV-10 because these
changes are unreleased.


### D-201 — Mocked external publishers (M11.7)

A sample test that runs payment as `external` against a mocked HTTP server uses a test-only stub `EventTransport`.
The stub advertises inbound support, returns a no-op subscription handle, never delivers, completes sends normally,
and reports a neutral `stub` broker id. The mocked publisher emits no events, just as its HTTP calls are stubbed.
This does not permit `InMemoryEventTransport` for external crossings: TL0076 and transport validation stay unchanged.
Real external-publisher delivery is exercised by the Kafka hybrid sample; mock contexts test HTTP behavior only.
Under D-203 the stub is `topolith-spring-test`'s public `StubEventTransport`.

### D-202 — Batch subscribe (M11 gate)

`EventTransport.subscribe(Map<Subscription, Consumer<Envelope>>)` replaces the per-subscription call. The host calls
it once at lifecycle start, only with at least one subscription, passing an unmodifiable map in crossing order. The
transport starts delivery only inside the call, so a shared destination or consumer group never runs before every
callback is registered. The one returned handle is idempotent, is closed on stop, and stops all consumption before
it releases the callbacks. A record of a type with no callback on a shared destination is still acknowledged and
skipped (D-196); a record arriving once closing has begun is never acknowledged, and the host's callbacks throw
after stop. A plain `UnsupportedOperationException` from the call reports TL0077 for each subscription; the internal
`ActivationFailure` still attributes TL0077 to one subscription. The Kafka, AMQP and Cloud Stream adapters reject a
second batch overlapping a group that is still open, and a failed start stops and releases what the batch started.
The internal `EventSubscriptionLifecycle.activateSubscriptions` barrier is removed; `prepareOutputs` stays.

Rationale: per-subscription calls let the native adapters start a shared container on the first type and acknowledge
the waiting backlog of the others, and close types one at a time while the container kept consuming (INV-4). Custom
transports, and adapter modules that must not depend on `spring.boot.internal`, can now be correct with shared
destinations and consumer groups, with no call-order contract. The SPI is still `@Incubating`.
Alternatives: a javadoc-only ordering rule (unimplementable for custom transports, which never learn when
subscribing ends); a `default void start()` hook (needs a matching stop rule and is easy to misimplement).

### D-203 — Delivery durability for every transport (M11 gate)

A host with a selected event transport requires durable delivery whenever it has an internal publisher or at least
one subscription. `topolith-spring-boot` checks this once the transport is selected, before any subscription, so
custom and future transports are covered and no adapter repeats the rule:

- **Internal publisher.** Every `@TopolithEvent` of an internal module is externalized (R-EVT-05), whether or not a
  listener of it is visible in this host, so the rule covers every internal publisher, not only publishers of a
  crossing event. It needs a registry-backed externalizer over a persistent Event Publication Registry.
- **Subscription.** It needs a persistent Event Publication Registry: the inbound republication is recorded, so a
  failed after-commit listener is resubmitted after the broker has acknowledged the message.
- Otherwise startup fails with TL0074: one diagnostic naming the internal publishers and known listeners, and one
  per subscription naming its event, publisher and listener. The message adds "Spring Modulith is missing" when
  Modulith's registry class is absent. TL0074 is unreleased, so widening it is allowed under INV-10 (as D-200 did
  for TL0015 and TL0078).

Detection goes through the internal seam `spring.boot.internal.EventDeliveryDurability`, with no compile dependency
on Modulith. `topolith-events`' Modulith adapter supplies it: inbound is durable with exactly one
`EventPublicationRegistry` and one `EventPublicationRepository` (a registry alone is memory-only); outbound is durable
when, in addition, Topolith's registry-backed externalizer is registered. Only the selected transport, or a seam bean
that is not a transport, counts. The per-adapter `TopolithEventRegistryAutoConfiguration` is removed; the adapter
keeps its earlier TL0074 fail-fast while it creates the externalizer.

Test transports (`InMemoryEventTransport` and any internal `TestEventTransport`) satisfy both directions through the
seam and keep their own redelivery semantics (D-194); TL0076 still restricts the in-memory transport only. When a
registry-backed externalizer is present, the in-memory transport leaves sending to it, so each event is sent once.

- **Stub transport.** `topolith-spring-test` adds the public `@Incubating` `StubEventTransport` for D-201 contexts,
  where a publisher or listener is mocked or absent and delivery is not under test. It takes a broker family token
  (default `stub`), records each send and each subscription as read-only views, advertises inbound support, returns
  a no-op idempotent subscription handle and never delivers. It satisfies both directions through the internal seam
  (its two seam methods are documented as internal; callers need no internal type), and is not a
  `TestEventTransport`, so it may serve external crossings. The samples use
  it in place of their hand-written stub; sample code imports no `spring.boot.internal` type. Delivery tests use
  `InMemoryEventTransport` or a real broker.

An event of an internal module published while a transport exists but before it is resolved, during singleton
initialization, fails with `IllegalStateException` instead of being dropped.

Rationale: the registry check lived only in `topolith-events`, so a Cloud Stream host without it, or a custom
transport on `topolith-spring-boot`, dropped every event silently, and a listener-only host ran without the registry
R-EVT-06's at-least-once delivery relies on (INV-4).
Alternatives: a TL0074 check per adapter (reproduces the gap for every custom and future adapter); documenting
at-most-once delivery for listener-only hosts (rejected by owner).

### D-204 — Event type kinds (M11 gate)

Events are routed by exact class: the publication capture and the delivery policy look a published value up by
`getClass().getName()` in `publishes`, and the inbound deserializes to the listed class. A subtype of a marked
interface or class therefore never matched: with an external publisher the event was never sent, and with a loopback
publisher the in-process copy was not suppressed, so the transport was bypassed and placement parity broke
(INV-4, INV-6).

`@TopolithEvent` may mark only a **record** or a **final, concrete (non-abstract) top-level or static nested class**.
An interface, annotation, enum, abstract class, non-final class or inner (non-static) class fails with TL0068. TL0068
is unreleased, so widening it from "misplaced" is allowed under INV-10 (as D-200 and D-203 did). It is checked:

- **At compile time** by the processor, for each marked type in an api package or compiled in the module: the message
  names the type, the module and the reason. The api-package check stays and is reported independently.
- **In `topolith:verify`**, over each compiled marked type and each `publishes` entry of a hand-written descriptor
  that resolves to a class file: the same TL0068, so adopters with hand-written descriptors fail at build, not at
  startup. It reads class-file flags only (a build-time probe, with no runtime hint).
- **At startup**, in `EventListenerCheck`, over every `publishes` entry of an activated (not `none`, INV-2) module or
  API descriptor, however it reached the runtime: processor-generated, hand-written, older, or baked by AOT. A class
  that does not resolve keeps its current diagnostic.

**Enums are rejected.** (1) An enum constant with a body is an anonymous subclass whose `getClass()` is `Foo$1`, so
the exact-class lookup misses it: the very loss this decision closes. (2) An enum carries no payload, so it round-trips
(TL0070) and deserializes inbound only as a bare name, and no event needs one. (3) Accepting only enums without
constant bodies is a rule the processor, `topolith:verify` and the startup check could not state as simply as "record
or final class".

Rationale: a descriptor lists concrete classes, and a runtime that can only match them exactly must refuse the kinds
that have subtypes.
Alternatives: a runtime hierarchy lookup (complicates inbound deserialization and the descriptor's `listens`, which
would have to name abstract types); allowing non-final classes with an exact-class contract (silent loss for
subclasses).

### D-205 — Interoperating AMQP adapters (M11 gate)

D-200 said the adapters of one broker family interoperate, but only the envelope codec was shared. The native AMQP
adapter declared `FanoutExchange(destination)` while Cloud Stream's RabbitMQ binder declared its default topic exchange
under the same name, and the two named their queues differently. Whichever declared second got a broker 406
(PRECONDITION_FAILED); Cloud Stream's binder logs a failed declaration instead of raising it. Now:

- **Exchange.** Every destination is a durable, non-auto-delete **fanout** exchange. Topolith sets `exchangeType=fanout`,
  `exchangeDurable=true` and `exchangeAutoDelete=false` on every Cloud Stream RabbitMQ binding it creates, producer and
  consumer (`StreamBinderPolicy`); the routing key is ignored.
- **Queue.** The native adapter declares the durable queue `<destination>.<group>`, with group
  `application + "." + listeningModule`: Cloud Stream's name (`prefix=""`, `queueNameGroupOnly=false`), the same
  arguments (none), bound to the destination's exchange. It runs one container per queue and dispatches by
  `topolith-event-type`; a type absent from a shared destination's subscriptions is acknowledged and skipped (D-196).
  Replicas running different adapters, as in a rolling switch between native and Cloud Stream, therefore share one queue:
  no duplicate delivery and no orphaned queue.
- **Failures.** A declaration failure (exchange, queue or binding: a 406, a refused connection, authentication) in the
  native adapter's `subscribe` raises `EventSubscriptionLifecycle.ActivationFailure`, which the host reports as TL0077
  naming destination, consumer group and the broker's cause; a native send's exchange declaration failure names the
  destination. In Cloud Stream, any non-duplicate `RuntimeException` from a consumer binding in `subscribe` is wrapped the
  same way, so an adopter sees one code whichever adapter is selected. Cloud Stream's background binding retry and
  the RabbitMQ binder's logged declaration failures would hide such a failure; D-206 verifies every binding instead.
  Duplicate-subscription `IllegalStateException`s stay raw.
- **Kafka** needed no change: both adapters use the topic as the destination, the UTF-8 JSON payload with no key,
  `topolith-*` header bytes (including `topolith-context-<base64url key>`) and the consumer group id
  `application.listeningModule`; the tests show a native and a Cloud Stream listener of one subscription join one group.
- **Migration (unreleased).** An exchange declared as a topic exchange by an earlier Cloud Stream run (the binder
  default) conflicts with the fanout declaration: delete it (or use another destination) before starting the host;
  otherwise the host fails startup with TL0077 or TL0080 (D-206).
  Native hosts always declared fanout. Native queues were named `<group>` before; queues left under that name receive
  nothing and can be deleted.
- **Limit.** A Cloud Stream binder other than RabbitMQ, Kafka or the test binder stays unsupported (D-198). A consumer
  group must not span adapters of different broker families.

Rationale: a mixed fleet and a rolling adapter switch need equal exchange and queue declarations; fanout is the native
adapter's existing semantic, and a per-destination queue is what Cloud Stream can express without restructuring its
inbound.
Alternatives: one queue per host and module with Cloud Stream `queueNameGroupOnly=true` (needs a Cloud Stream inbound
restructure, since the destination's binding and callbacks are per destination); documenting that a group must not span
adapters (a rolling switch would duplicate or lose events).
Source: M11 gate, 2026-12-03; owner. AC-EVT-34, AC-EVT-39, AC-VAL-16.

### D-206 — Verified Cloud Stream bindings (M11 gate)

D-205 left a gap: with the Cloud Stream adapter a broker failure while binding never surfaced. The RabbitMQ binder's
provisioner only logs a failed exchange, queue or binding declaration (a 406 against a topic exchange, a refused
connection), and Cloud Stream retries a binding the binder did raise in the background
(`spring.cloud.stream.binding-retry-interval`, default 30 seconds). A listener host started without consuming while
publishers' events were confirmed and dropped as unroutable (D-197): silent loss (INV-4). Now, after Cloud Stream binds
each Topolith binding, `StreamBinderPolicy` verifies it, without changing any binder setting of the adopter's:

- **Bound.** A binding Cloud Stream handed to its background retry (`BindingService.LateBinding`) is a failure.
- **RabbitMQ.** Through the binder's own connection factory (the producer binding's `RabbitTemplate`, the binder's
  `connectionFactory` for a consumer; `RabbitBindingCheck`, loaded only once the RabbitMQ binder is selected, so
  spring-rabbit stays optional): the destination exchange exists and is the durable fanout D-205 declares (a passive
  declare, then an equivalent declare, which a broker answers with 406 on a type mismatch); for a consumer also that the
  `<destination>.<group>` queue exists, and its binding to the exchange is re-declared (AMQP has no passive binding
  check; the declaration is idempotent). The check uses a plain template with no retry on the binder's main
  connection. When the check is what opens that connection (the deferred producer check below), the binder's admin
  re-runs its own declarations first, and its fixed retry adds about 17 seconds before a rejected one fails.
- **Running.** A consumer binding with auto-startup that is not running after binding is a failure. With auto-startup
  `false` the running check is skipped; the bound and RabbitMQ checks still run.
- **Listener: fail closed.** Any failure of a consumer binding, including a binder whose internals differ from what
  the check reads (no connection factory), fails `subscribe` with `ActivationFailure`, which the host reports as
  TL0077 naming destination, group and the broker's cause. A listener that never consumes is silent loss, and the
  native AMQP adapter raises TL0077 on any declaration failure too.
- **Publisher: structural or configuration failure.** A broker that answers but rejects Topolith (406 wrong exchange
  type, 403 `ACCESS_REFUSED`, an authentication failure), a binding Cloud Stream retries for another reason, or binder
  internals the check cannot read (no endpoint or `RabbitTemplate`) fail `prepareOutput` with TL0080 naming the
  destination and the broker's cause.
- **Publisher: unreachable broker.** A publisher whose broker cannot be reached at startup logs a WARN naming the
  destination and the cause, and starts. Publications are durable in the registry (D-203), so an outage at startup is no
  loss: sends fail, publications stay incomplete and are resubmitted, as with the native AMQP adapter, which starts
  and fails per send. The unreachable class is a cause chain holding `java.net.ConnectException`,
  `java.net.UnknownHostException`, `java.net.NoRouteToHostException`, `java.net.SocketTimeoutException`,
  `java.util.concurrent.TimeoutException`, `org.springframework.amqp.AmqpTimeoutException`, or Kafka's
  `org.apache.kafka.common.errors.TimeoutException`, `DisconnectException` or `NetworkException` (matched by class
  name, so neither broker client becomes mandatory). A Kafka producer binding that Cloud Stream retries counts as
  unreachable only when its recorded error names one of those Kafka or JDK classes or is empty (`LateBinding` keeps
  only the cause's message, and the Kafka provisioner's own 30-second operation timeout is a message-less
  `java.util.concurrent.TimeoutException`); Cloud Stream keeps retrying it, and sends fail ("no subscribers") until
  the retry binds. A RabbitMQ
  producer binding is created even with the broker down (the provisioner defers its declarations), so its exchange
  check is deferred instead: `StreamTransport.bindOutput` runs it before the first send to that destination and
  again before each later send until it passes, then never again for that destination (a destination at a time, not
  per send). A 406 then fails that send with TL0080 naming the destination, so the publication stays incomplete; a
  send is never confirmed and then dropped. A Kafka binder that raises directly (`binding-retry-interval=0`) is
  discarded and bound again by the next send.
- **Bound on waiting.** Topolith adds no wait of its own: the checks run once, right after binding, bounded by the
  binder's own timeouts (`spring.rabbitmq.connection-timeout` and channel RPC timeout; the Kafka admin client's
  `default.api.timeout.ms` times the provisioner's fixed metadata retries).

Rationale: one loud diagnostic whichever adapter an adopter chooses, and a publisher's availability not coupled to
the broker's at startup, which the durable registry already makes safe.
Alternatives: documenting the limit (silent loss stays); forcing `binding-retry-interval=0` (overrides an adopter
setting and still misses the RabbitMQ provisioner's logged declarations); failing a publisher on an unreachable
broker (couples publisher availability to the broker, unlike the native adapters).
Source: M11 gate, 2026-12-03; owner. AC-EVT-39.

### D-207 — spring-amqp in the Cloud Stream module's Rabbit binder check (M11 gate)

D-206's `RabbitBindingCheck` uses spring-amqp's `RabbitTemplate` and `ConnectionFactory`, which AC-BUILD-27's layering
rule (`org.springframework.amqp..` only in `topolith-events`) rejected. The rule now also allows
`io.github.rey5137.topolith.spring.cloud..`, for that check only. `topolith-spring-cloud` declares spring-rabbit
`optional`, and `StreamBinderPolicy` reaches `RabbitBindingCheck` only once the Cloud Stream Rabbit binder is
selected, which brings spring-rabbit, so the module has no hard spring-amqp dependency. Core, boot, test and every
other package still fail the rule.

Rationale: the broker check must use the binder's own connection factory (D-206), which is spring-amqp's type.
Alternatives: reflection on the binder's connection factory (brittle, no type safety); moving the check into
`topolith-events` (it would need Cloud Stream types, which `events` must not import).
Source: M11 gate, 2026-12-03; owner. AC-BUILD-27, D-206, INV-7.

### D-208 — Contract-type rule for published events (Q-35)

`TopolithArchitecture.Rule.CONTRACT_TYPES` also checks each event type a module or API descriptor lists in
`publishes`: the type itself and every non-static field, record components and inherited fields included, with each
type argument, against D-56's list (entities, `Slice`/`Page`, `BaseStream`, `InputStream`, Hibernate proxies and
collections, `java.lang.reflect.Proxy`). The rule key stays `topolith: contract types` (D-64), so an existing frozen
baseline records the new violations only on an explicit re-freeze. Events are found from descriptors, never by
scanning for `@TopolithEvent`.

Rationale: such a field cannot survive external delivery (INV-6), and D-188's by-value check catches it only for an
event a test publishes. Checking fields, not getters, matches what records and final classes (D-204) carry.
Alternatives: a seventh rule (changes `rules()` and the freeze store layout); getter-based checking (misses
Jackson field access).
Source: owner, 2026-12-03. R-ARCH-02, AC-ARCH-38, Q-35, D-188, D-204.
