# 21 — Test support

This file specifies 0.1 test helpers for selecting module modes, wiring external dependencies and passing internal
calls by value. It also specifies the shared tests for the reference topologies and the mode matrix.

## Rules

### R-TEST-01 — Mode configuration

`topolith-spring-test` supplies per-mode test configuration for the supported 0.1 modes. Implements INV-3, P-3, D-18 and D-62.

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
  mock serves but never records the readiness check's `GET /<id>/.topolith/api-version` (D-65), so `requests()` holds
  only the test's own calls whenever the check arrives (at ready or after a refresh, D-50). `@BeforeEach` stubs survive (the reset runs before them); `@BeforeAll`
  stubs do not. `reset()` leaves no built-in endpoint to lose: an unstubbed path, including
  `/<id>/.topolith/api-version`, answers 404 before and after a reset. The listener creates no lazy bean.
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
other modules' selections alone. The runner closes each context, including failed callbacks; no cached Spring test
context or process-global mode is changed. Keep the test subclass outside the module's package (D-85). This helper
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
