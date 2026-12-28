# 62 — Release scope and roadmap

This file defines the 0.1, 0.2 and 0.3 release scopes, milestone exits, RFC coverage and exclusions.
It maps RFC sections to the child rules that implement them.

## Rules

### R-ROAD-01 — Release scope

Release 0.1.0 consists of core, Spring Boot and optional Cloud integrations, processor, Spring test support, BOM and
reference samples. It supports internal, external, loopback and none modes, inclusion-based activation, fixed URL and
service-id endpoints, timeouts, startup validation, ProblemDetail errors, ArchUnit rules, refresh and restart-pending
status. It also carries RFC 0001 §10's "0.2: Parity and loopback" row (the §6 parity rules, loopback mode, the by-value
proxy, latency and fault injection, the mode matrix and Observation tags) and the retry, circuit-breaker and
idempotency work D-16 deferred (D-74), and the answers RFC 0002 gives to the questions still open before 0.1.0
(D-110 through D-126, built in M8.2 through M8.8), and RFC 0003's gateway audiences on servlet hosts (D-138 through
D-146, built in M9), and RFC 0004's native images and mode-aware events (D-170 through D-184, built in M10 and
M11). It implements INV-1 through INV-10 and D-1 through D-25 to the extent not deferred below.

Release criteria include AC-BUILD-01, AC-EXT-09, AC-TEST-05, AC-TEST-06, AC-TEST-14 and AC-TEST-15; refresh is covered
by AC-MODE-13 and AC-EXT-18 through AC-EXT-24. Mode-aware events ship in 0.1.0, folding RFC 0001 §10's event scope
into this release (D-184); AC-EVT-17 covers the monolith, Kafka hybrid and native sample exit criterion.

Release 0.2.0 adds the bytecode extraction report, recorded call evidence, topology as configuration and Kubernetes
`Service` and values output (D-210, RFC 0005). These are M12 through M15.

Release 0.3.0 delivers RFC 0001 §10's legacy-adoption row through RFC 0006 (D-255): module configuration files (M16),
the `topolith:adopt` goal (M17), data-ownership checks (M18), and the legacy pilot, docs and release (M19).
Gradle stays out of scope.

Release 0.4.0 hardens what 0.3 ships and adds no feature (D-305): Boot names, event delivery and release safety
(M20), identity, persistence, calls and events (M21), adoption and table ownership (M22), and test support and the
release (M23).

### R-ROAD-02 — Milestone exits

The 0.1.0 milestones are M0 spec and bootstrap, M1 modules and activation, M2 external mode, M3 boundaries, M4
reference adopter and release tooling, M5 parity and loopback, M6 call context and observability, M7 resilience, M8
hardening and documentation, M9 gateway audiences, M10 native images and AOT and M11 mode-aware events (D-74, D-133,
D-146, D-184); the tag and publication await a later
decision. Implements P-3 and P-4.

- AC-ROAD-01 (M1.5): A two-module host covers internal and none combinations without non-internal contributions.
- AC-ROAD-02 (M2.5): A hybrid host passes the same contract tests as the monolith.

Other exit criteria are AC-CI-03, AC-CI-04, AC-ARCH-01, AC-ARCH-11, AC-BUILD-13 and AC-BUILD-14.

The 0.2.0 milestone exits are (D-210):

- M12: the fixture product's report lists every seeded finding and no other blocker (RFC 0001 §10's criterion),
  the sample's `payment` reports zero blockers, `topolith-tooling` is on no runtime module's class path, and every M12
  TL code is raised by a test.
- M13: a fixture with a call in a loop and a bounce-back chain shows both as recorded costs naming their tests, the
  recorder off writes nothing, and a `none` module has no recorder entry (AC-REP-24, AC-REP-25, AC-TEST-31/36).
  Every enabled eligible internal start is attributed explicitly or retained in a reconciled audit, across HTTP,
  executors/common-pool, schedules/listeners and reactive hops; no ownership comes from active-test cardinality.
  Missing/conflicting linkage or ownership and unfinished tracked work fail TL0084; identified fixture/autonomous
  activity and known late starts remain visible without invented findings. Maven generates the run id and shares
  an absolute root with test JVMs/report; launcher/coordinator finalization prevents stale or partial v2 evidence.
  Recording-only propagation preserves host semantics, exclusive-context ownership is labelled non-causal and
  loopback/external exclusions remain (D-226, D-230 through D-235; AC-TEST-40..51). Both outputs show audit/coverage,
  legacy v1 says unknown, and the sample's inherited HTTP route proves its exact row/report attribution; the mode
  matrix and CI consume the named finalized run (AC-REP-30, AC-REP-32..35).
- M14: every sample host starts from `samples/topology.yml` and passes its suite, each build check and the startup
  conflict fail with their TL codes in tests, outside sources override with their origin shown, an AOT host built from
  the file passes the drift check, and a host without the generated resource adds no generated source or its
  conflict check. Module files still load under R-CONF-01 (R-TOPO-01 through R-TOPO-04, AC-TOPO-01 through
  AC-TOPO-21, AC-VAL-19; `api/18-topology.md`).
- M15: the sample's serving deployables get a `Service` and values fragment whose names match each host's
  `remote.service-id`, and 0.2.0 is ready to tag on the owner's decision.

The 0.3.0 milestone exits are (D-255):

- M16: module configuration files load only for `internal` and `loopback` modules, a host value wins, tests raise
  TL0093 and TL0094, and an AOT host carries the same sources (R-CONF-01).
- M17: a fixture for every adoption step shows `DONE`, `TODO` and `NOT_APPLICABLE`, apply is idempotent and refuses
  an existing target, and the history SQL prevents migrations from running twice.
- M18: a cross-owner statement fails in internal and loopback mode with module, table, owner and calling frame.
  A baselined statement passes and removing its baseline entry is permanent. The report lists a recorded shared
  table.
- M19: the legacy sample runs bundled in the monolith and standalone (RFC 0001 §10's criterion), and 0.3.0 is ready
  to tag on the owner's decision.

The 0.4.0 milestone exits are (D-305):

- M20: the name and transport contract tests run in CI, and no release step can publish an unchecked bundle.
- M21: the layout matrix, the leave-no-trace test and the extended parity matrix run in CI.
- M22: the report and the runtime check agree on one table for every row of the dialect matrix.
- M23: the full verify passes three times in a row without test reruns, and 0.4.0 is ready to tag on the owner's
  decision.

## RFC 0001 0.1 coverage

Items below refer to RFC 0001; rows for design sections cover the parts used by 0.1, with later features excluded below.

| RFC section or item | Rule ids |
|---|---|
| Summary: metadata, topology, standard Spring | R-DESC-01, R-MODE-01, R-MODE-02 |
| Summary: repository layouts | R-BUILD-01, R-BUILD-03, R-BUILD-05 |
| Motivation R1–R3: multi-module repo, adoption, bundling | R-BUILD-03, R-BUILD-04, R-BUILD-05 |
| Motivation R4–R6: endpoint choice, own boundaries, minimal API | R-EXT-02, R-ARCH-01, R-DESC-01 |
| §2: metadata, extension points, explicit modes | R-DESC-01, R-MODE-01, R-MODE-02 |
| §2: override, strict boundaries | R-EXT-06, R-ARCH-03 |
| §3.1: descriptor, provides, version, API JAR | R-DESC-01, R-DESC-02, R-DESC-03 |
| §3.2: modes, inclusion and auto-configuration | R-MODE-01, R-MODE-02, R-MODE-03, R-EXT-01 |
| §3.2: persistence | R-MODE-04 |
| §3.3: startup validation | R-VAL-01, R-VAL-02, R-VAL-03 |
| §3.3: API-version major readiness warning | R-VAL-04 |
| §4.1: 0.1 framework modules and samples | R-BUILD-01, R-BUILD-03 |
| §4.2: API-only business module dependencies | R-BUILD-02, R-ARCH-01 |
| §4.3: adoption checklist and external consumption before adoption | R-BUILD-05, R-EXT-01, R-EXT-06 |
| §4.4: normal host, platform, dependency enforcers, latest-module CI | R-BUILD-04 |
| §5: contracts, service groups, endpoint selection and discovery | R-EXT-01, R-EXT-02 |
| §5: timeouts, resilience, errors, exposure, client escape hatches | R-DESC-05, R-EXT-03, R-EXT-04, R-EXT-05, R-EXT-06, R-EXT-14, R-EXT-15 |
| §3.2: loopback mode | R-MODE-01, R-MODE-06, R-EXT-09 |
| §6: D-2 transaction boundary; contract types in the M3.1 plan | R-EXT-07, R-ARCH-02 |
| §6: mutation (by-value proxy) | R-TEST-04 |
| §6: latency and failure (loopback, fault injection, mode matrix) | R-EXT-10, R-TEST-05 |
| §8: API-only dependencies and architecture | R-BUILD-02, R-ARCH-01 |
| §8: frozen baseline and startup enforcement | R-ARCH-03, R-ARCH-04, R-ARCH-05 |
| §9: deterministic modes and AOT in 0.1 (D-170, D-184) | R-MODE-01, R-AOT-01, R-AOT-02 |
| §10: 0.1 components and modes | R-ROAD-01, R-BUILD-01, R-MODE-01 |
| §10: activation, endpoints, timeouts and startup validation | R-MODE-02, R-MODE-04, R-EXT-02, R-EXT-03, R-VAL-01 |
| §10: ProblemDetail errors and ArchUnit rules | R-EXT-04, R-ARCH-01, R-ARCH-02 |
| §10: reference adopter and release exit | R-BUILD-03, R-TEST-03, R-ROAD-01 |
| §10: "0.2: Parity and loopback" row, moved into 0.1.0 (D-74) | R-ROAD-01, R-MODE-06, R-EXT-09, R-EXT-10, R-TEST-04, R-TEST-05 |
| §11: D-1 through D-5 as resolved in reference/92 | R-BUILD-06, R-EXT-07, R-EXT-01, R-ARCH-03, R-MODE-01 |
| §12: inclusion, explicit mode and metadata | R-MODE-01, R-MODE-02, R-DESC-01 |
| §12: platform, ownership and fixed prefix | R-BUILD-04, R-VAL-02, R-EXT-05 |
| Compatibility: incubating public types | R-BUILD-06 |
| RFC 0004 Part N, N-1: recorded topology, drift, refresh and service ids | R-AOT-01 |
| RFC 0004 Part N, N-2 and N-3: generated sets, descriptors and hints | R-AOT-02 |
| RFC 0004 Part N, N-4: Maven plugin and verify goal | R-BUILD-01, R-BUILD-02 |
| RFC 0004 Part N, N-5: JVM AOT and native CI, scope and exceptions | R-AOT-02, R-BUILD-05, R-BUILD-06 |

## RFC 0005 Part T coverage (0.2)

| RFC section | Binding rules |
|---|---|
| T-1: versioned file, module settings and service resolution | R-TOPO-01 |
| T-2: goal, generated resource and AOT | R-TOPO-02, R-AOT-01 |
| T-3: file and host class-path build checks | R-TOPO-03, R-MODE-01 |
| T-4: source placement, packaged conflicts and outside origins | R-TOPO-04, R-VAL-05 |
| T-5: hosts without the file | R-TOPO-02, R-TOPO-04 |
| T-6: sample migration | R-TOPO-04 (AC-TOPO-20) |

## RFC 0006 coverage (0.3)

| RFC section | Spec or plan |
|---|---|
| C-1 through C-3: module configuration files | R-CONF-01, R-MODE-01, R-TOPO-04, R-AOT-01 |
| A-1 through A-4: adoption goal, checks and apply | R-ADOPT-01 through R-ADOPT-03, R-BUILD-01 |
| O-1, O-2: test data ownership and attribution | R-ARCH-08 (D-260, D-261, D-282 through D-284, D-288) |
| O-3: explicit freeze and shrink-only table baseline | R-ARCH-03 (D-262, D-285, D-287, D-288) |
| O-4: recorded shared tables | R-REP-03 (D-263, D-286 through D-288) |
| P-1: adoption pilot, documentation and release | R-ADOPT-04, AC-BUILD-33, AC-BUILD-34, [M19 plan][m19-plan] |

[m19-plan]: ../../plan/mvp-plan.md#20-m19--pilot-and-030

## RFC 0002 0.1 coverage

| RFC 0002 question | Decision | Rule ids | Slice |
|---|---|---|---|
| Q-11: consumer-implemented SPIs, `@Bean`-provided contracts | D-110 | R-DESC-02, R-DESC-03 | M8.3 |
| Q-13: excluded Topolith auto-configuration | D-111 | R-MODE-02 | M8.2 |
| Q-16: a Pattern A module's migrations on its own DataSource | D-112 | R-MODE-04 | M8.3 |
| Q-17: R2DBC, MongoDB and MyBatis per module | D-113 | R-MODE-04 | M8.4 |
| Q-18: host MyBatis mapper locations | D-114 | R-MODE-04 | M8.2 |
| Q-19: modules without contracts | D-115 | R-DESC-01, R-DESC-04, R-MODE-01 | M8.2 |
| Q-21: checked exceptions | D-116 | R-EXT-04 | M8.5 |
| Q-22: 4xx without a problem, JDK exceptions | D-117 | R-EXT-04, R-EXT-12 | M8.5 |
| Q-24: waiting for the remote version check | D-118 | R-VAL-04, R-TEST-06 | M8.7 |
| Q-26: by-value proxy on by default, `warn` valve | D-119 | R-TEST-04 | M8.7 |
| Q-27: loopback and events | D-120 | R-MODE-06 | built in M11 (D-177) |
| Q-28: session-token relay, unauthenticated relay warning | D-121 | R-EXT-13 | M8.8 |
| Q-29: context carriers | D-122 | R-EXT-12 | M8.8 |
| Q-30: Micrometer's `error` tag | D-123 | R-EXT-11 | M8.7 |
| Q-31: circuit-breaker adapter | D-124 | R-EXT-15 | decision only |
| Q-32: routes for listed contracts | D-125 | R-EXT-05, R-DESC-02 | M8.6 |
| Q-33: route coverage of exposed and loopback modules | D-126 | R-EXT-05 | M8.3 |

## 0.2 exclusions

- RFC 0002: a declared exception's payload beyond its message (Q-21 option C) is later; a second supported
  circuit-breaker implementation and its selection key (D-124) are later; both can be added without breaking 0.1.0.
- RFC §4.3, §8 and §10: the automated adoption goal, per-module config tooling and data-ownership checks are 0.3;
  0.1 includes the adoption documentation and persistence isolation (D-210).
- RFC §8 and §10: the Modulith bridge, graph docs, Backstage export, API compatibility gate, hybrid local development
  and Consul registrar SPI are later. D-11 requires the topology actuator status in 0.1 despite the RFC's later row.
- RFC 0003 §9 (D-146): a per-module audience source path override, a gateway audience on its own port, OpenAPI groups
  per audience, WebSocket and SSE through the gateway, reactive gateways hosting modules and generated configuration
  for other gateways are later.
- RFC 0004 (D-174): an AOT or native host does not refresh Spring Cloud settings, and its LoadBalancer service ids are
  fixed at build time. The `topolith:verify` goal has no Gradle equivalent yet (D-173).
- Contract proxies (D-187): AOT pre-generates class-based `ContractTransactionBoundary` and `ByValue` proxies,
  including possible frozen CGLIB wrappers, and registers JDK proxy hints. Concrete inner contract providers, including
  constructor arguments with inferred module ownership, are supported. Boundary providers from interface-returning
  factories remain a native limit; declare the concrete provider type (generated factory ownership can fail TL0044).
  `ByValue` uses declared interfaces at AOT runtime; plain JVM proxy shape can differ with unchanged contract behavior
  (INV-6). Final handler providers still fail with TL0029. Type or proxy-chain changes require an AOT rebuild.
- Persistence on native (D-174): JPA with Flyway or Liquibase is native-tested through the payment suite. MyBatis
  mapper proxies and Mongo or R2DBC repositories get no Topolith hints and are unverified.
- RFC §10: runtime topology changes, in-JVM isolation of unmodified services and a built-in saga engine are not
  planned.
