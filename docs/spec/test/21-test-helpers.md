# 21 — Test support

This file specifies 0.1 test helpers for selecting module modes, wiring external dependencies and passing internal
calls by value. It also specifies the shared tests for the reference topologies and the mode matrix.
The 0.2 call recorder supplies test evidence to the extraction report (R-REP-03).

## Rules

### R-TEST-01 — Mode configuration

`topolith-spring-test` supplies per-mode test configuration for the supported 0.1 modes. Implements INV-3, P-3, D-18 and D-62.
In Spring Boot tests, `@TopolithModuleMode` applies before module configuration selection (R-CONF-01).
The builder's `applyTo(ApplicationContextRunner)` loads module configuration through an initializer before
refresh (D-272). Without a module configuration selection, an `internal` or `loopback` module that ships a
configuration resource fails with TL0095 in a bare runner, a plain `AnnotationConfigApplicationContext`, or an
`@SpringJUnitConfig` context (R-CONF-01).

- AC-TEST-01 (M3.4): A test can select `internal`, `external` or `none` for a module through the helper. The
  annotation overrides application config only: when inlined test properties (`@SpringBootTest(properties)`,
  `@TestPropertySource(properties)`) or dynamic properties set the same `mode`, `remote.url` or `remote.service-id` to a
  different value, context load fails with `IllegalStateException` naming the module, the key and both values; a
  same-valued property passes. The check covers `@TestPropertySource` files (also with a placeholder location or a
  custom `factory`) and `DynamicPropertyRegistrar` beans, and annotations on a superclass or enclosing class. An
  `external`
  selection (annotation or builder) sets `remote.service-id` to the empty string, so a host that configures a service id
  starts and the mock URL wins. Selecting `internal` or `none` leaves a host service id untouched. No selection clears
  a host's explicit `spring.http.serviceclient.<id>.base-url` (AC-TEST-18).
  The builder's `applyTo` throws `IllegalStateException` naming a module that was selected without a mode. The context
  customizer factory and the test execution listener are package-private and load through `spring.factories`.
- AC-TEST-02 (M3.4): Helper-selected `none` leaves no implementation contributions in the test context, also when the
  host configures a service id.
- AC-TEST-16 (M5.3): A test can select `loopback` through the annotation and the builder's `loopback()`; the selection
  sets `remote.url` and `remote.service-id` to the empty string, so a host that configures either starts in loopback,
  and R-TEST-01's conflict check covers it as it covers the other modes.
- AC-TEST-18 (M5.3): A selection never clears Boot's `spring.http.serviceclient.<id>.base-url`: under an `external`
  selection a host value that differs from the mock URL fails with TL0003 naming both keys (AC-EXT-25), and under a
  `loopback` selection any host value fails with TL0003 naming the key and the fix (remove it, R-MODE-06).

### R-TEST-02 — External dependency test wiring

`topolith-spring-test` provides mock-server wiring for external dependencies. Implements INV-6, P-2, D-18 and D-62.

- AC-TEST-03 (M3.4): An external contract call reaches a test-configured mock server through the helper. A
  context-owned mock server's stubs and recorded requests are cleared before and after each test method (as Spring
  Boot's `MockReset` does for mock beans), so tests sharing a cached context never see each other's stubs or calls. The
  mock serves but never records the readiness check's `GET /<id>/.topolith/handshake` (D-65), so `requests()` holds
  only the test's own calls whenever the check arrives (at ready or after a refresh, D-50). `@BeforeEach` stubs survive (the reset runs before them); `@BeforeAll`
  stubs do not. `reset()` leaves no built-in endpoint to lose: an unstubbed path, including
  `/<id>/.topolith/handshake`, answers 404 before and after a reset. The listener creates no lazy bean.
- AC-TEST-04 (M3.4): A mock-server error exercises the external client's API exception mapping.
  `problem(method, path, type, message)` writes the status the provider writes (merged `@ResponseStatus`, else 500; a
  non-error status becomes 500); the explicit-status overload rejects a status outside 400-599, or one that differs from a
  `@ResponseStatus`-derived status, with `IllegalArgumentException`; both overloads reject `ModuleUnavailableException`
  the same way; `unavailable(method, path, downstreamModuleId)` writes the provider's 503 with its fixed
  detail and the downstream module id. Status, content type and the `type`, `status`, `detail`, `exception` and
  `module` members equal `ModuleExceptionResolver`'s output for a declared exception with a `@ResponseStatus`, one
  without, and `ModuleUnavailableException`. The mock writes the exception class it is given, so pass the declared
  contract type, which may be checked. Every stubbed response carries `Topolith-Module: <id>`; an unstubbed 404
  has no such header.

### R-TEST-03 — Reference topology tests

The same payment tests exercise the monolith, hybrid and `none` hosts; the `none` case checks absent contributions.
Implements INV-2 and INV-6.

- AC-TEST-05 (M4.1): The same payment test cases pass in monolith, hybrid and `none` host configurations.
- AC-TEST-06 (M4.1): The `none` host has no disabled-module beans, routes, tables or auto-configurations.
- AC-TEST-07 (M4.2): Hybrid end-to-end tests exercise both a fixed URL and Consul discovery with Testcontainers.

### R-TEST-04 — By-value proxy

`topolith-spring-test` can put a by-value proxy in front of an internal module's contracts, so an internal call passes
its arguments and result by value as an HTTP call does (INV-6), and a mutation that would leak between caller and
provider in internal mode fails the test instead of passing unseen (D-79). A test enables it with `@TopolithByValue` on
the test class (the module ids; no id means every internal module; inherited and found on enclosing classes like
`@TopolithModuleMode`) or with the builder's `byValue()` after `internal()`. Contract types the round trip cannot carry
(`Page`, `Stream`, entities) are R-ARCH-02's to reject statically; the proxy rejects them again at run time.
`@TopolithByValue` in a context with no JSON HTTP message converter fails context load with `IllegalStateException`,
and the proxy never wraps a mock (a `@MockitoBean` or `@MockitoSpyBean` contract bean).

- **Copies.** A call through an enabled module's contract bean serializes each argument with the JSON mapper of the
  host's HTTP message converters (the one the module's HTTP service group would use in external mode) and hands the
  provider the copy read back by the parameter's generic type; the result is serialized the same way and the caller gets
  the copy read back by the method's generic return type. `null` and `void` pass unchanged.
- **Detection.** The proxy fails with an `AssertionError` naming the module, the contract method, the argument index or
  the result, and the first JSON path that differs, when:
  - the provider has changed an argument: the copy it received serializes differently after the call, returned or
    thrown, than before it;
  - the provider changes an argument after the call returned (it kept the copy): each argument copy is kept with its
    serialized form after the call and serialized again at each later call to the module and at the end of the test
    method;
  - the provider changes an object after returning it: each returned object is kept with its serialized form and
    serialized again at each later call to the module and at the end of the test method;
  - an argument or result does not survive the round trip: serializing or reading it back fails, or the copy serializes
    differently from the original (a field lost or renamed on the way).

  A changed argument or a failed round trip is thrown at the call in place of its result, and a later change at the
  next call to the module. Every violation is also recorded, and the test execution listener fails the test method in
  `afterTestMethod` when one was recorded during it, so code under test that catches the error cannot hide it. Kept
  objects and records are released after each test method. A caller changing its own original argument, or its own
  copy of a result, is not a failure (D-79). A change made on another thread after the test method ended is not seen.
- **Exceptions.** A declared exception the provider throws (R-EXT-04) reaches the caller rebuilt as the caller's
  translation rebuilds it: the declared type through its public `(String)` or no-arg constructor, with the message and
  the original as suppressed. That is the nearest class of the thrown one's superclass chain in an api package (a
  subclass outside them arrives as its api-package ancestor), or `IllegalArgumentException`, `IllegalStateException`
  or `UnsupportedOperationException` (a subclass such as `NumberFormatException` arrives as that JDK class, message
  only, no cause). A checked exception is rebuilt only when the invoked contract method's `throws` clause names a
  supertype of the rebuilt class (D-116, D-117). `ModuleUnavailableException` and every other exception pass as
  thrown (D-55).
- **Scope.** The proxy wraps only internal modules, and a bean by its owner as D-61 and D-110 define it: a bean that
  implements a contract its definition's module lists in `provides` belongs to that module even when its class lies
  outside the module's package (a factory result, a library implementation); otherwise the bean's class decides. The
  proxy wraps only internal modules: an enabled module in `loopback` or `external` mode already crosses
  HTTP, and a `none` module has no calls, so none of them gets a proxy. An id that no descriptor names fails context
  load with `IllegalStateException` naming it. Without `@TopolithByValue` or `byValue()` there is no proxy and no
  recorded state (until M8.7; see Default below), and the proxy does not change R-EXT-07's transaction boundary.
- **Default and release valve (D-119).** With `topolith-spring-test` on the classpath, every Spring TestContext
  context (`@SpringBootTest`, test slices that include Topolith) wraps every internal module's contracts by default;
  `@TopolithByValue` with ids narrows the proxy to those modules. `topolith.test.parity`, read from the test context's
  `Environment` (`@TestPropertySource`, `@SpringBootTest(properties)`, a test `application.properties`), is `fail`
  (the default) or `warn`; any other value fails context load with `IllegalStateException`, and there is no `off`
  (P-2). With `warn` every violation is logged once as warning TL0045 (new, M8.7) naming the module, the method, the
  argument index or result and the first differing JSON path, never a value; the call returns the provider's own
  result or exception in place of the failing copy, and the listener fails nothing. An `ApplicationContextRunner`
  context has no test context, so `byValue()` stays opt-in there. Under the default, a context with no JSON HTTP
  message converter fails context load as above, with a fix naming Jackson, only when an internal module has at least
  one provided contract bean the proxy would wrap; a context whose internal modules provide no contract (D-115) or
  only mocked ones loads without a converter and has no proxy.

Implements INV-6, P-2, D-55, D-74, D-79 and D-119.

- AC-TEST-08 (M5.2): With the proxy on, a call to an internal module's contract hands the provider copies of its
  arguments and the caller a copy of the result, equal as JSON and read by generic type (a `List` of contract records
  included); without it, the provider receives the caller's own instances (until M8.7, D-119: then only in an
  `ApplicationContextRunner` context without `byValue()`).
- AC-TEST-09 (M5.2): A provider that changes its argument during the call fails the call with an `AssertionError`
  naming the module, the method, the argument index and the changed path; a caller that changes its own original
  argument after the call does not fail.
- AC-TEST-10 (M5.2): A provider that changes an argument it kept, or an object it returned, after the call fails at the
  next call to the module and fails the test method through the listener, also when the code under test catches the
  error; nothing is kept past the test method.
- AC-TEST-11 (M5.2): An argument or result that does not survive the round trip (a `Page`, a type without a creator, a
  field lost on the way) fails the call with an `AssertionError` naming the type.
- AC-TEST-12 (M5.2): A declared exception reaches the caller as its declared type with its message; a checked
  exception named in `throws`, a subclass outside the api packages and a JDK-declared exception or its subclass reach
  it as over HTTP (D-116, D-117); `ModuleUnavailableException` and an undeclared exception pass as thrown.
- AC-TEST-13 (M5.2): An unknown module id, or a context with no JSON HTTP message converter, fails context load with
  `IllegalStateException`; an external or `none` module and a mocked contract bean get no proxy, and a test without the
  annotation or `byValue()` has none (until M8.7, D-119: then AC-TEST-26 replaces this clause).
- AC-TEST-17 (M5.3): A `loopback` module named by `@TopolithByValue` gets no proxy; its calls are copied by HTTP alone.
- AC-TEST-26 (M8.7): A `@SpringBootTest` without `@TopolithByValue` wraps every internal module's contracts and fails a
  provider that changes its argument; `@TopolithByValue("payment")` wraps only payment; an external, loopback or `none`
  module, a mocked contract bean and an `ApplicationContextRunner` context without `byValue()` get no proxy. Without a
  JSON HTTP message converter, a context whose internal module provides a contract fails context load with
  `IllegalStateException`, while one whose only internal module has no contracts loads.
- AC-TEST-27 (M8.7): With `topolith.test.parity=warn`, a provider that changes its argument, keeps and changes a copy,
  or returns a value that does not survive the round trip logs TL0045 (new, M8.7) once per violation, naming the
  module, method and path and no value, the caller gets the provider's own result, and the test method passes.
- AC-TEST-28 (M8.7): `topolith.test.parity=off` or any value other than `fail` and `warn` fails context load with
  `IllegalStateException` naming the key and its two values.
- AC-TEST-29 (M8 gate): A bean that implements a contract its definition's module lists in `provides` is wrapped
  although its class lies outside the module's package (a JDK proxy from a factory, or a class in another
  module's package); a mutation by its provider fails, naming the definition's module (D-110).

### R-TEST-05 — Mode matrix

A parity test is one test class run against a module in `internal`, `loopback` and `external` mode. In 0.1.0 the matrix
is a shared abstract test class with one concrete subclass per mode, each selecting the mode through R-TEST-01's helper
or its host's configuration (D-80, amended by D-161 for the two-placement servlet helper, which does not enable the by-value proxy, so
contract-call parity still needs the subclass matrix). The internal run enables
the by-value proxy for the module under test (R-TEST-04), the loopback run uses a listening server
(`RANDOM_PORT`, R-MODE-06), and
the external run reaches a real provider or a `TopolithMockServer`. The samples run the shared payment tests of
`samples/payment-tests` (R-TEST-03) as the matrix: the monolith host with payment internal under the by-value proxy and
again with payment loopback, and the hybrid host with payment external against the payment service. The matrix checks
contract-call parity only: events, persistence and listeners behave as in `internal` mode, and event parity is RFC 0001
§7 (0.3) (Q-27). In a loopback run a test class must be outside the module's package: "inside the module" is the package
alone (package = module, by design), so a test class in the module's package or a subpackage fails with
TL0032, because it would get the provider and never cross HTTP (D-85). The matrix also compares the call context
across modes: the `topolith.module.call` observation (R-EXT-11), the listed MDC keys and tenant the provider sees
(R-EXT-12), the provider's `Authentication` by principal name and authorities with token relay (R-EXT-13, D-94), and
`@Idempotent` retry and circuit-breaker exception survival (R-EXT-14, R-EXT-15, D-101 through D-103). Event parity
in loopback follows D-120 when events land.

For audience placement parity (R-AUD-05), extend the `@Incubating` abstract `TopolithPlacementTest` and name the
module in its constructor, for example `PaymentParityTest() { super("payment"); }`. Its inherited JUnit 6
`@ParameterizedClass` runs every test method once with `internal` and once with `loopback`. Call
`withPlacement(WebApplicationContextRunner)` for each test's context, then `run(...)`; supply a listening servlet
server on port zero and the host's other explicit module selections. `placement()` exposes the current `Mode`.
The helper uses R-TEST-01's mode properties, clears stale remote URL/service-id settings for loopback, and leaves
other modules' selections alone. It loads module configuration through an initializer before refresh (D-272).
The runner closes each context, including failed callbacks. Keep the test subclass outside the module's package
(D-85). The helper leaves cached Spring test contexts and process-global modes alone. This helper
requires JUnit Jupiter Params 6 and does not add a three-placement or external-provider runner (D-161).

Implements INV-6, P-2, D-74, D-80, D-85, D-87, D-91, D-94 and D-101 through D-103, D-161.

- AC-TEST-30 (M9.8): One class extending `TopolithPlacementTest` runs its same plain module-route test in internal
  and loopback contexts, asserts each effective mode, reaches the route through a listening server, clears stale
  loopback remote settings, and preserves another module's explicit selection. It requires no SCG dependency.
- AC-TEST-14 (M5.5): The shared payment test cases pass with payment internal under the by-value proxy, loopback, and
  external against the payment service, and each run asserts that payment runs in the mode it names.
- AC-TEST-19 (M5 gate): In a loopback context, a `@MockitoBean` and a `@MockitoSpyBean` of the module's contract in a test
  class outside the module's package apply to the module's group client and the context starts: a caller outside the
  module reaches the mock, or the spy, which still calls through HTTP, and the provider and its routes stay. A by-name
  override that names the provider's bean still targets the provider (D-84); it is not covered.
- AC-TEST-20 (M5 gate): A test class in a loopback module's package, a subpackage or a static nested class there fails
  with TL0032 naming the class and the module when its instance is prepared; a test class outside every module package, in a
  sibling package sharing the module's name prefix, or in an `internal` or `external` module's package does not.
- AC-TEST-15 (M5.5): A deliberately mutable payment fixture, whose provider changes an argument or a result it
  returned, fails the by-value run with R-TEST-04's `AssertionError`; a fixture contract returning `Page` fails both
  `TopolithArchitecture.verify()` (R-ARCH-02) and the by-value round trip.
- AC-TEST-21 (M6.2): In each mode-matrix run a shared payment test's contract call records one
  `topolith.module.call` observation, and its contextual name and its `module.id`, `caller.module`, `contract`,
  `method` and `exception` values are the same in the internal, loopback and external runs, with `module.mode` naming
  the run's mode.
- AC-TEST-22 (M6.4): In each mode-matrix run a call made with a bearer-token `Authentication` reaches the payment
  provider with the same principal name and authorities: unchanged on the caller's thread in the internal run, and
  relayed end to end over HTTP to the provider's resource-server `Authentication` in the loopback run and, against
  the payment service, in the external run.
- AC-TEST-23 (M6.3): In each mode-matrix run the payment provider sees the caller's value of a listed MDC key and the
  caller's tenant, the same in the internal, loopback and external runs.
- AC-TEST-24 (M7.4): In the sample payment tests, an `@Idempotent` read contract method succeeds across the `internal`,
  `loopback` and `external` runs; in the `loopback` run with `remote.retry.max-attempts` above `1` and a seeded
  R-EXT-10 fault, the `@Idempotent` read method retries and recovers while a non-idempotent payment mutation makes one
  attempt and fails with `ModuleUnavailableException`; and in the `loopback` and `external` runs with
  `remote.circuit-breaker.enabled=true`, a declared payment exception survives the breaker as the declared exception
  type without opening the circuit.

### R-TEST-06 — Waiting for the remote version check

`TopolithTestSupport` (public, `@Incubating`, `io.github.rey5137.topolith.spring.test`) offers
`static boolean awaitVersionChecks(ApplicationContext context, Duration timeout)`: it waits until the remote API-version
checks R-VAL-04 started at readiness, and any a refresh started, have finished and logged, and returns `false` when the
timeout passes first. It reaches the check through the D-109 internal seam, returns `true` at once for a context with
no external module or before readiness, and fails with `IllegalArgumentException` for a negative timeout. A test that
asserts on TL0015 or TL0023 calls it before asserting (D-118). Implements INV-4 and D-118.

- AC-TEST-25 (M8.7): After `awaitVersionChecks(context, timeout)` returns `true`, the TL0015 for an unreachable external
  provider and the TL0023 for a major mismatch are in the captured log; it returns `false` when the provider answers
  after the timeout, and `true` at once for a context with no external module.

### R-TEST-07 — Call recorder

`topolith-spring-test` supplies a context-wide `ObservationHandler` for `topolith.module.call` (R-EXT-11), enabled
by `topolith.test.record-calls=true` in the test context's `Environment`, default `false`. Off registers no recorder,
accessor, executor adapter, HTTP filter/customizer, reactive bridge or audit state and touches no recording files or
directories, including old evidence. Implements INV-2, INV-4, INV-6, INV-7 and D-226 through D-235; RFC 0005 Amendment 1
is accepted (2026-12-06, owner).

**Activation (D-232, D-235).** Recording requires a usable, non-no-op `ObservationRegistry`, enabled module-call
observations and the recording/session infrastructure. Missing requirements or explicitly disabling these
observations fails setup with TL0084. Host observation predicates remain authoritative: the coverage is of enabled
eligible observation starts, not calls suppressed upstream. Without `spring-tx`, transaction counts are zero without
loading its classes. Use `io.micrometer:context-propagation` as a direct dependency of `topolith-spring-test` when its
adapters require it. Servlet, reactive, Boot-client and broker adapters each have a class-presence guard; an unused
optional integration's absence is safe and appears in capabilities. Do not scan module implementations, instantiate
dormant beans or create scheduler/listener infrastructure to install recording. Non-internal implementations remain
inactive; their existing external clients are unchanged (INV-2, INV-7).

**Eligibility and definitions (D-226, D-230).** Record every enabled eligible start in the owning context, whatever
thread starts it, including calls that later throw. Skip a call whose caller or callee runs `loopback`, `external` or
`none` (`_host` may call an internal module), and its observable module-call descendants. Such calls contribute no
recorded row, audit eligible-start count, root maximum or nested chain, with or without tracing. A test invocation
header does not restore loopback ancestry; D-226's exclusion remains.

At start, follow `Observation.Context#getParentObservation` through all ancestors, skipping other observation names,
and combine it with explicitly captured immutable recorder ancestry without duplicating ancestors. The root is the
outermost module call in that proven chain, or this eligible start if no module-call ancestor exists. A propagated
continuation keeps that root even after its production observation stops; do not reopen it. A claimed ancestor that
cannot be recovered is a linkage gap, not permission to invent a root. Invocation identity alone establishes no
parent and separate HTTP chains remain independent. A bounce-back's callee equals a proven ancestor's caller; its
chain starts at that caller, follows intervening module-call callees and ends at the current callee. Record each
matching ancestor, aggregating identical chains; siblings and later independent roots never supply ancestry.

In-transaction means `TransactionSynchronizationManager.isActualTransactionActive()` at observation start before
R-EXT-07 suspends the caller transaction, matching D-2's counter. `ModuleCallContext` has no transaction key. Count
starts exactly once even when the handler is discovered twice.

**Invocation ownership (D-230).** Each invocation gets a unique opaque identity, including repeated/parameterized
executions of one public name. Resolve its owner only from an explicit context-bound invocation token, a captured
recorder ancestor or a declared exclusive-context session. Conflicting sources are an audit failure; never select
one silently. Zero, one or many active tests establishes no owner. Public identity remains the concrete binary test
class plus `#` and method name; repeated invocations aggregate only under that public name in the current run.
Internal identities isolate concurrent invocations and are never persisted as transport tokens.

An opt-in exclusive-context session binds a fresh context permanently to one invocation, rejects reuse or a second
owner, and labels attribution `exclusive-context` rather than `causal`. Late calls retain that original owner.
External inputs must be isolated by the test. Ownership of opaque context activity neither proves causality nor
invents a root or parent. Independent owned contexts may run concurrently.

**Propagation (D-235, D-236).** A private context registry/snapshot factory captures only recorder identity and
immutable ancestry, never the global accessor registry, transaction, security, tenant or MDC state. Restore within
bounded execution scopes and clear them on completion, error and cancellation. Do not enable global automatic
propagation or change production observation parents, results, exceptions, delivery, rollback or transaction suspension
(INV-6).

- Managed `TestRestTemplate`, `RestTestClient`, `WebTestClient` and `MockMvc` capture identity per request,
  not at cached-client construction. Send `X-Topolith-Test-Recording` only to the test host initially; MockMvc may
  use a request attribute.
  The test-server filter validates context-bound short-lived opaque tokens, consumes the header before application
  handling, supports asynchronous servlet dispatch and clears scope on completion/error. Topolith's own outbound
  clients strip it and never forward it, including redirects to another destination. Unmanaged clients require an
  explicit `@Incubating TopolithRecordingHttpClients` adapter: `restTemplate(context, testHost, client, redirectGuard)`,
  `restClient(context, testHost, builder, redirectGuard)` and `webClient(context, testHost, builder, redirectGuard)`.
  `testHost` is the test server's origin URI; `redirectGuard` opts in for that client alongside the global setting.
  With recording off they return the same client/builder unchanged. Class-fixture requests carry their identified
  activity; absent tokens preserve the thread's existing recorder state. Tokens for finished invocations resolve as
  `late` and are released only after client exchanges or session close. The header contains no credentials,
  payload, trace id or parent link. An opt-in redirect guard per client or globally via
  `topolith.test.record-calls.redirect-guard=true` retains the client's redirect policy, TLS and timeouts while
  ensuring only the test host receives the header through redirects. Apache HttpClient 5 and Reactor Netty use
  native execution/redirect hooks on the existing clients, behind class-presence guards; no transport is rebuilt
  from scratch. JDK and Simple retain their settings; Simple never follows a change of scheme. The default is `false`;
  invalid values fail setup TL0084. Unguarded clients retain their transports, which may forward the header, and produce
  one WARN per test
  context naming the clients and how to opt in, repeated only when new unguarded clients appear. HTTPS retains the
  client's TLS transport and warns that the guard is skipped. Unsupported transports (including Jetty and custom
  factories/connectors) work unchanged, skip the guard and are named in the WARN, never TL0084. Native derived
  `TestRestTemplate` clients inherit recording from their builder. Mock-bound clients are exempt; no warning is logged
  when all network clients are guarded.
- Decorate supported Spring executors at submission, composing existing decorators, including the executor actually
  selected by `@Async`. A privately constructed `AsyncConfigurer` executor needs the explicit adapter. Offer captured
  task/function wrappers or an explicit executor for `CompletableFuture`; raw common-pool work is still captured and
  audited when it starts an eligible observation, never silently assumed autonomous.
  Virtual-thread `SimpleAsyncTaskExecutor` tasks with an active concurrency limit and
  `rejectTasksWhenLimitReached=true` are tracked only from task start because Spring exposes no in-place rejection hook
  for that path.
- Supported in-process asynchronous and after-commit listeners capture at submission, preserving their delivery,
  rollback and listener-transaction behavior. Broker delivery needs an explicit test correlation adapter or consumer
  scope. Autonomous scheduled ticks carry no test from task registration; test-controlled scheduled work may use an
  explicit scope. Positively identified autonomous work remains visible without a guessed owner.
- WebFlux carries identity and ancestry in Reactor Context through deferred subscription and scheduler hops, restoring
  only recorder state around execution, including cleanup on cancellation and error. A servlet ThreadLocal alone is
  insufficient; unrelated accessors and global propagation settings remain unchanged.

**Audit and failure partition (D-231, D-232).** Every eligible start belongs exactly once to `attributed`,
`unattributed`, `late` or `fixture`. `autonomous` is a subset of `unattributed`, never an additional start.
`eligible-starts = attributed + unattributed + late + fixture`; `linkage-gaps` counts starts lacking claimed ancestry
and `outstanding` counts tracked work, separately. `unlinked-attributed` is the subset of attributed starts with
missing claimed ancestry; these remain audit-only and never emit a call row. Identified startup/class-fixture work
is `fixture`; zero active methods alone is not identification. Autonomous scheduler ticks and broker deliveries without
test correlation are
counted without failing only when positively identified. A token for a finished invocation produces `late` against
its original public name, excluded from per-test findings; it does not by itself fail. Record tuple counts and
category/reason codes for all gaps, with the original public test name when known. Unassigned starts lacking a class
owner live in the manifest's context audit, never in an arbitrary active class's file; known-owner starts, including
late starts, live in that class's audit. Aggregate these disjoint audits exactly once at run level.

TL0084 fails verification for an unknown/invalid token, conflicting ownership, an unattributed start not positively
identified as autonomous/fixture work, a missing parent claimed as linked, missing required infrastructure, or
tracked work outstanding at the deadline. Known late work fails only if it also exposes such a failure, including
outstanding tracked work or conflicting/invalid ownership. Persist the diagnostics before failing the test lifecycle;
never throw a recording-verification failure into the observed business call. Malformed/unreadable evidence is
TL0083 at report ingestion; valid but incomplete evidence is TL0084 under both report fail-on settings.

**Output and run coordination (D-234).** `topolith.test.record-calls.directory` names the root. Maven's per-project
`topolith:prepare-recording` goal, bound to `initialize`, generates a fresh opaque run id, creates the run claim and
sets project properties `topolith.test.record-calls.run-id` and `topolith.test.record-calls.directory`. It never
requires an adopter-supplied id and rejects a Maven run-id override. The directory is normalized and absolute,
defaulting to `${project.build.directory}/topolith/calls`; an explicit Maven directory override must be absolute
or setup fails TL0084, avoiding Surefire/Failsafe user-property precedence changing the resolved location. A repeated
prepare in that project/session reuses its claim; a new Maven session gets a fresh id. Project
properties isolate reactor projects. Surefire/Failsafe must pass these properties in `systemPropertyVariables`, as
shown by RFC 0005 Amendment 1's fixed configuration. With those executions/wiring installed,
`-Dtopolith.test.record-calls=true` is the only adopter setting; custom build and test working directories cannot
split writer and reader locations. The report in the same Maven session reads those project properties.

Non-Maven/IDE launchers accept explicit run-id/directory properties. If no id is supplied the launcher coordinator
generates one per launcher session, creates the claim before tests and announces the id and directory. Its default
root is `target/topolith/calls` relative to that launcher's JVM working directory. Multiple JVMs share one
coordinator's id and absolute root. A later report must explicitly name both; it never guesses from disk. A standalone
Maven report can read such a finalized run using those explicit properties without invoking prepare.

**V2 files (D-231, amending D-227).** Write UTF-8 JSONL with a final newline under
`<root>/runs/<run-id>/<concrete binary test class>.jsonl`. Each class file has one first `header`, zero or more sorted
`call` objects and exactly one last `audit` object; an enabled zero-call class still writes header and audit. The
mandatory header is deliberately invalid as a v1 row so older strict readers reject v2 visibly.

| Object | Required keys in order and values |
| --- | --- |
| `header` | `type: "header"`, `format-version: 2`, `run-id` (opaque string), `test-class` (binary filename stem). |
| `call` | `type: "call"`, v1 keys below in order; only attributed starts with proven roots. |
| `audit` | `type: "audit"`, `run-id`, `status`, `policy`, `capabilities`, the counters below, `reasons`. |

Audit `status` is `open`, `complete` or `failed`. `policy` is `causal`, `exclusive-context` or `mixed` for an aggregate;
the manifest retains each context's constituent policy. `capabilities` is an object of integration names to booleans:
`http-servlet`, `http-reactive`, `test-rest-template`, `web-test-client`, `mock-mvc`, `spring-executor`,
`completable-future`, `scheduled`, `in-process-listener`, `broker`, `reactor`, `exclusive-context`. False means that
adapter is unavailable, not that an observed start may be discarded. Counters are non-negative integers:
`eligible-starts`, `attributed`, `unattributed`, `late`, `fixture`, `autonomous`, `linkage-gaps`, `outstanding`,
`unlinked-attributed` (at most both `attributed` and `linkage-gaps`).
`reasons` is a sorted array of objects with `category`, `code`, positive `count`, optional `tuple` (caller, callee,
contract, method strings) and optional `test` (original public name); no unknown test is fabricated. Categories are
`unattributed`, `late`, `fixture`, `linkage-gap`, `outstanding`, `infrastructure`. Codes are `missing-token`,
`invalid-token`, `conflicting-owner`, `finished-invocation`, `startup`, `class-fixture`, `autonomous-scheduled`,
`autonomous-broker`, `missing-parent`, `deadline`, `missing-infrastructure`, `invalid-configuration`,
`participant-incomplete`, `publication-failed`, `run-mismatch`. Sort by category, code, tuple, test; combine identical
entries. Reasons may describe overlapping failures; only the partition counters reconcile eligible starts.

| Call key | Value |
| --- | --- |
| `test` | Public identity above; the class matches the header and filename. |
| `caller` | `caller.module` module id, or `_host`. |
| `callee` | `module.id` module id. |
| `contract` | Fully qualified `contract` name. |
| `method` | Simple `method` name, matching D-87; overloads share counts. |
| `count` | Positive integer: starts for this test and tuple. |
| `largest-per-root` | Positive integer: maximum starts for this tuple in one root. |
| `in-transaction` | Integer from zero through `count`, as defined above. |
| `roots` | Array of objects: `root` (test-local non-negative integer), `count` (positive integer). |
| `nested` | Array of objects: `chain` (ordered module-id string array), `count` (positive integer). |

Allocate distinct root ordinals within each public name, never reused by another invocation of that name in the run;
all proven descendants share the ordinal. Sort `roots` by ordinal, one entry per root; their sum is `count` and their
maximum is `largest-per-root`. This lets R-REP-03 combine callers within one root without summing independent roots.
A `nested` chain has at least three ids, begins and ends with the row's callee and has its caller penultimate; each
chain's count is at most `count`. No bounce-back means `nested: []`. Sort calls by
`(test, caller, callee, contract, method)` and chains lexicographically. No arguments, results, exception messages,
tenant/authentication values, transport tokens, trace ids or timestamps appear in evidence.

The run directory also contains immutable `claim.json` (`format-version: 2`, `run-id`) and atomic `manifest.json`:
`format-version: 2`, `run-id`, `status`, `coverage-scope` (`maven-executions` or `launcher-session`),
`expected-classes` (sorted unique concrete binary class names for Maven, otherwise `null`),
`files` (sorted unique class filenames), `participants` (sorted objects with opaque `id`, `status`, `files`) and
`contexts` (sorted objects with opaque `id`, `policy`, `capabilities`, `audit`).
The coordinator alone owns the claim and registers participants before their first test. Context `audit` objects use
the audit vocabulary above for starts without a known class; even zero-count contexts retain policy/capabilities.
Participant `files` lists its class outputs; their union is the manifest's `files`. Status values are `open`,
`complete`, `failed`. Class audits' `attributed` equals their call-count sum plus `unlinked-attributed`. Run totals
sum the disjoint class and context audits. No registered participants is missing infrastructure, never successful empty
coverage. Registration alone is not Maven's expected inventory: finalization independently reconciles the execution
reports below. Control/lock files are not call inputs; unexpected class JSONL files, incomplete participants,
foreign ids or absent listed files
prevent finalization/ingestion. Never combine legacy flat files or another run with a v2 manifest.

**SQL hit sidecars (D-263, D-288).** With recording enabled, the data-ownership listener records cross-owner hits,
including frozen pairs and hits on test-served provider threads. It resolves the schema on the connection when it
records the hit. The evidence belongs to the participant that ran the SQL and needs no attributed contract call
or test class. It leaves contract-call and observation audit totals unchanged.

Before completing, a participant with SQL hits atomically publishes a UTF-8 JSONL sidecar with a final newline at
`<root>/runs/<run-id>/sql/<filename>.jsonl`. It lists the normalized run-relative path in its optional `sql-files`
array. The coordinator seals the manifest's optional `sql-files` array as the sorted unique union of those paths.
Every path belongs to exactly one participant. Validate the sidecars before sealing and read exactly that manifest
list for a selected finalized run. Absent `sql-files` arrays mean empty lists, so existing v2 runs remain valid.

The first line has `type: "sql-header"`, `format-version: 2`, `run-id` and `participant-id`. Both ids must match
the manifest entry. Each subsequent line has `type: "sql-hit"`, the attributed `module` id, `data-source` (the
`DataSource` bean name even in a context with one bean), `table` (the resolved `schema.table`, with a catalog
prefix only when explicitly named), the `owner` module id, the SQL calling frame as `call-site`, the boolean
`single-data-source` (whether the test context has exactly one `DataSource` bean), and a positive integer `count`.
The module and owner ids must differ. The bean name, table and calling site are nonempty strings. Aggregate and
sort tuples within each participant by `module`, `data-source`, `table`, `owner`, `call-site` and
`single-data-source` in that order. Use one row per tuple. The flag selects the R-ARCH-03 baseline line form
without starting the recording context.

Malformed SQL records, headers, or duplicate claims are TL0083 with the offending file named. Missing or unlisted
sidecars and well-formed records for another run or participant are TL0084. Apply the recording publication and
cleanup rules to sidecars and count class files and call observations as before.

**Lifecycle and publication (D-233).** The Spring listener opens/closes each invocation around per-method setup,
execution and teardown; retain failed tests' starts. Positively identified startup/class fixtures are audit-only.
Publish the class's accumulated rows and audit atomically after each invocation, keeping status open until
verification; cached contexts never exchange identities or retain previous-run counts. `afterTestClass` verifies
its tracked work with a default five-second deadline. `topolith.test.record-calls.verification-timeout-ms` is a
positive integer, default `5000`; invalid values fail setup with TL0084. On timeout persist outstanding counts and
fail with TL0084. Never turn unfinished work into complete coverage by increasing or expiring the deadline.

A JUnit Platform launcher-session integration starts before participating classes, registers the participant and
performs final verification/completion at session close; late starts after class close still update the original
class audit through this boundary. A Maven build-level coordinator's `topolith:finalize-recording` goal, bound to
`verify`, seals registration after all participating test JVMs exit. Its independent expected inventory is the set
of test classes actually run by this build's recording Surefire/Failsafe executions, read from those executions'
own `TEST-*.xml` files in their configured reports directories, written by each fork independently of Topolith.
Use current-execution reports only; stale reports are not an inventory. If a reports directory is unavailable,
its reports cannot be read or current-build ownership
cannot be established, fail TL0084 rather than sealing from self-registration alone.

Publish `complete` only when every inventory class has this run's v2 class file with a verified audit, every
registered participant completed and the executions' results show no fork crash or timeout, even if failures are
ignored. A missing class file, a file outside the inventory, an incomplete participant, a fork crash/timeout or
unavailable execution results leaves the manifest `failed` with TL0084. This detects fork B never registering even
when fork A registers and completes: B's independent execution report still requires B's class file. Missing
launcher integration, interruption or failed class/session verification cannot yield complete evidence either.

Non-Maven/IDE launchers finalize at launcher-session close without an independent execution inventory; their manifest
uses `coverage-scope: "launcher-session"` and `expected-classes: null`. Both report formats show that scope alongside
`coverage: "verified"` for a completed window, explicitly limited to that launcher session's participating tests,
without claiming Maven execution-inventory reconciliation. Maven uses `coverage-scope: "maven-executions"`.
Report ingestion validates completion, scope and inventory/file membership; it cannot substitute for test-time
verification. A `test`-only Maven lifecycle must invoke finalize explicitly after
tests and before the report; `mvn verify topolith:report` runs it through the fixed lifecycle wiring. Repeating
finalize returns the established result without republishing/count inflation; no participant may join a sealed run.

Keep minimal closed-invocation ownership until session finalization to diagnose late work, then release recorder
invocations, evidence, audit state and run/session references, including failed finalization and an early session
end. The session also releases its attached recorder references. An exclusive context retains only the permanent
ownership marker needed to reject reuse under D-238; a causal cached context can attach to a fresh session.
After release, HTTP token resolution, executor completion and reactive signals are recording no-ops. Module calls
and executor submissions without an attached session still execute, but neither record nor restore released state.
Detach adapters from the completed recording and clear recorder scopes without modifying unrelated host state.
Publication failure fails the test with `IllegalStateException` naming the file and leaves the run incomplete.
Duplicate class writers coordinate through the coordinator or fail; never overwrite another writer's rows. Atomic
replacement leaves no partially written file as current evidence. Clean temporaries on success/failure; after a crash
scavenge abandoned temporary writes only once their owner has stopped, never bless the interrupted run. Old completed
runs remain until explicit cleanup.
Recording promises coverage through finalization, not arbitrary later work; tests must join required work within
that window. Reruns use fresh ids, so deleted, renamed or unselected classes and recording-off leftovers cannot be
mistaken for current evidence. Legacy v1 coverage is unknown (R-REP-03).

- AC-TEST-31 (M13.2): With the property absent or `false`, a contract call registers no recorder, retains no state
  and creates no output; existing recording files remain unchanged. All new integrations obey AC-TEST-47.
- AC-TEST-32 (M13.2, amended M13.5): An enabled test writes the exact v2 path, header/call/audit keys, types and
  ordering; repeated/parameterized invocations and overloads aggregate as specified, concrete classes do not, and
  excluded private values are absent. A missing/no-op registry or explicitly disabled module observations fails
  setup with TL0084; host predicates remain authoritative and their scope is declared.
- AC-TEST-33 (M13.2, amended M13.5): Eleven starts in one root have maximum eleven, another root with ten does not
  make twenty-one. Cross-caller and intervening non-module observations retain one ordinal; explicit recorder
  continuations retain it after the production parent stops. Repeated invocations never reuse roots.
- AC-TEST-34 (M13.2, amended M13.5): Direct/multi-hop bounce-backs record every proven ancestor chain, including
  explicit continuations; ordinary nested calls, siblings and later roots do not. Identity without ancestry never
  invents linkage; missing claimed parents are audited and fail TL0084.
- AC-TEST-35 (M13.2): A call started in a transaction increments `in-transaction`, one outside does not; a provider
  callback does not inherit its suspended caller transaction. Throwing calls still count; without `spring-tx` the
  count is zero and no transaction classes load.
- AC-TEST-36 (M13.2): A `none` module contributes no row as caller or callee while an internal peer records.
- AC-TEST-37 (M13.2): Loopback/external calls and observable descendants are skipped with/without tracing; an
  independent eligible internal chain still records. No HTTP root is joined to a client root without proven
  ancestry; skipped calls contribute no maximum or nested chain. D-226's exclusion remains.
- AC-TEST-38 (M13.2, amended M13.5): Identified startup/class fixtures are audit-only; method setup/teardown and
  failed-test starts are included. Cached contexts, concurrent classes and fresh reruns isolate state and counts.
  Late work remains with its original owner through launcher finalization; state is released at that boundary.
- AC-TEST-39 (M13.2, amended M13.5): I/O failure names the file, fails the test and leaves no successful partial run
  or temporary write. Interrupted output is incomplete; abandoned temporaries are cleaned only after their owner
  stops. Concurrent class writers coordinate or fail, never overwrite, and reruns cannot ingest stale files.
- AC-TEST-40 (M13.6): RANDOM_PORT requests through managed `TestRestTemplate`, `RestTestClient`, `WebTestClient`,
  `MockMvc` and the unmanaged-client adapter record the
  exact originating invocation, including simultaneous requests, cached clients and async servlet dispatch.
  Missing/invalid/conflicting tokens retain audited starts and fail as specified. With the redirect guard, a cross-host
  redirect never carries the header on JDK, Simple, Apache HttpClient 5 and Reactor Netty; the client's TLS, redirect
  policy and timeouts are preserved. Simple never follows a change of scheme. Unsupported transports work unchanged
  and are named in the WARN, never TL0084. Native derived templates inherit recording. HTTPS retains the
  client's TLS transport, skips the guard and warns. Without the guard, WARNs name each unguarded client,
  including clients added later.
  Application handlers and Topolith outbound clients never receive/forward the header, including redirects.
- AC-TEST-41 (M13.7): `@Async`, executor `execute`/`submit` and wrapped CompletableFuture work capture at submission,
  preserve ownership/ancestry and a root's eleven descendant starts after its parent stops. Existing decorators run;
  private executors use the explicit adapter. Raw common-pool starts are retained as gaps and fail verification.
- AC-TEST-42 (M13.7): Autonomous scheduled/broker starts are retained without a guessed owner and counted without
  failure only when identified. Explicit scheduled/consumer scopes and correlation adapters attribute correctly;
  in-process async/after-commit delivery, rollback and listener transactions match recording off.
- AC-TEST-43 (M13.8): Deferred WebFlux subscription and scheduler hops preserve recorder state in Reactor Context;
  completion/cancellation/error clears it. Unrelated accessors/global propagation settings remain unchanged.
- AC-TEST-44 (M13.5): Overlapping methods, repeated invocations, classes and cached contexts never exchange identities
  or roots. Two active tests cause neither loss nor guessed ownership; exactly one active test is no fallback.
- AC-TEST-45 (M13.5): Delayed A starts during B remain late A, counted but excluded from findings. Unknown/invalid,
  conflicting and between-method starts persist exact counts/reasons and fail TL0084 unless positively identified
  fixture/autonomous activity; known late starts alone do not fail. Outstanding tracked work fails at the deadline.
- AC-TEST-46 (M13.8): Independent fresh exclusive contexts capture HTTP, executor/common-pool, scheduled/listener and
  reactive activity under declared ownership, label it non-causal, reject reuse/second ownership and preserve late
  ownership. No opaque source acquires invented parents; tests isolate external inputs.
- AC-TEST-47 (M13.5): Off registers no integration/state and touches no files. Missing required infrastructure fails
  setup with exact TL0084 in `ApplicationContextRunner`; absent optional libraries load safely with capabilities
  false. Installing adapters never activates dormant `none`/`external` beans, routes, listeners or scheduled tasks.
  Register the TL0084 `TopolithCode` constant and catalog-count test in this slice.
- AC-TEST-48 (M13.8): Recorder on/off preserves results, exceptions, transaction suspension, auth/MDC/tenant state and
  production observation parents across modes; no global accessor propagation or synchronous event substitution.
  Reuse AC-EXT-42/44/45 and AC-TEST-35 assertions, with/without tracing and optional libraries.
- AC-TEST-49 (M13.5): Zero-call classes still publish audit; class/context totals reconcile without double counting.
  Concurrent publication, interrupted writes, fresh reruns, foreign/reused ids, missing participants and early/failed
  finalization cannot produce successful partial evidence. Verify at class and launcher boundaries, default 5000 ms,
  positive configurable deadline, invalid configuration failure and timeout diagnostics persisted before TL0084.
- AC-TEST-50 (M13.5): With the fixed plugin executions and Surefire/Failsafe property wiring, recording=true alone
  generates a fresh Maven run id/claim and supplies the same id/absolute directory to every test JVM and the report,
  including forks, reactor projects and custom build/test working directories. Reject Maven id overrides. Duplicate
  prepare reuses the current session claim; a later session creates a new one; off touches nothing. Non-Maven/IDE
  defaults generate one launcher-session id, preserve explicit properties and announce the location/id for a later
  report, which must name them and never discover a run from disk.
- AC-TEST-51 (M13.5): The finalize-recording goal seals only after JVM exit and successful class/launcher verification;
  independently inventory the classes actually run from this build's recording Surefire/Failsafe `TEST-*.xml`
  reports, including custom reports directories. Require an exact match to this run's verified v2 class files,
  completed registered participants and execution results without fork crashes/timeouts, including ignored failures.
  Test fork A registers/completes while fork B never registers: B's XML inventory entry without a class file fails
  TL0084. Missing/extra class files, unavailable reports/results, missing integrations/completions, crashed/timed-out
  forks and zero participants cannot finalize; persist a failed manifest. Stale reports cannot satisfy the current
  execution inventory. Non-Maven/IDE completion
  has no independent inventory and both outputs label verified coverage launcher-session only. Duplicate finalize
  preserves its result/counts; no late participant joins. A test-only lifecycle requires explicit finalize; a
  later/standalone report uses the named finalized run without preparing a new one. Off leaves old runs untouched.
