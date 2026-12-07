# 13 — Validation and diagnostics

This file specifies startup topology validation, readiness version warnings and the topology actuator endpoint.
Diagnostic meanings are defined in `reference/90-catalog.md`.

## Rules

### R-VAL-01 — Fail invalid topology

Reject missing modes (TL0001), missing internal implementations (TL0002), invalid external endpoint selection
(TL0003), unmet required modules (TL0004), duplicate providers (TL0005), duplicate ids (TL0006), required-edge
cycles (TL0008), a mode for a module not on the classpath (TL0016), nested module packages (TL0017) and an internal
module whose host API descriptor and module descriptor declare different `provides` sets (TL0022). Validate descriptors
at startup, including hand-written ones; malformed descriptors fail with TL0013. Each failure includes its code and a
fix-it message. Implements INV-3, INV-4, D-19, D-31 and D-33.

- AC-VAL-01 (M1.5): Missing or conflicting external endpoint settings fail with TL0003 and a fix-it message.
- AC-VAL-02 (M1.5): Two providers of one contract fail with TL0005 and identify the contract and providers.
- AC-VAL-03 (M1.5): A malformed hand-written descriptor fails startup with TL0013 and a fix-it message.
- AC-VAL-04 (M1.5): Each topology failure includes an actionable fix-it message.
- AC-VAL-09 (M1.5): A valid hand-written descriptor is accepted and used for topology validation.
- AC-VAL-14 (M1.5): An internal module whose host API descriptor declares a different `provides` set fails with TL0022,
  naming the contracts unique to each side; the same host passes with the module `none` or `external` (D-33).

Mode and graph failure criteria are AC-MODE-02, AC-MODE-05, AC-MODE-08 and AC-DESC-08.

### R-VAL-02 — Ownership validation

Fail startup with TL0007 when a bean or auto-configuration is owned by a non-internal module. Determine ownership
from the declaring class or resource, not merely bean type. Implements INV-2, INV-4 and D-7. Ownership criteria are
AC-ARCH-09 and AC-ARCH-10.

### R-VAL-03 — Discovery integration

An external service id without the needed LoadBalancer integration fails startup with TL0009 and an actionable
starter hint. Implements INV-4 and P-3. Its criterion is AC-EXT-06.

### R-VAL-04 — Module handshake and API version readiness

At readiness compare the host API descriptor's `api-version` major against the internal module descriptor, or
against `apiVersion` from the external provider's `GET /<id>/.topolith/handshake` (D-200). A mismatch logs TL0023
once; it neither fails startup nor changes readiness. Read the handshake asynchronously for every external module
whose contracts or listened events this host uses, with R-EXT-03 timeouts and authentication hooks. An events-only
external module gets a client from `remote.*`. Unreachable, non-2xx, unreadable, oversized (over 256 KiB), unsupported
`formatVersion` or wrong `module` responses log one TL0015 and never TL0078. Closing interrupts outstanding checks;
no TL0015, TL0023 or TL0078 is logged after close starts (D-118). R-TEST-06's helper waits for the checks.

Only exposed internal or loopback modules serve the JSON handshake, under `ExposedEndpoints` and the existing
highest-precedence router mapping. Boot's `JsonWriter` writes it and `BasicJsonParser` reads it directly, without
classpath-dependent parser selection or reflection. Format 1 has `formatVersion`, `module`, `apiVersion`, and
`events`: `transport` is null without a selected transport, otherwise an object reserved for later members (`{}`);
`externalized` lists the module descriptor's `publishes` as `{type, destination, broker}`, empty without a transport.
Build reports once at refresh from `resolution.exposed()` and descriptors, using the externalizer's destination
resolver. Readers ignore unknown members; later members are optional; a breaking change raises `formatVersion`.

On a successful read, each listened event logs TL0078 once per (module, event) for the context's lifetime if transport
is null, the type is missing, the broker per destination differs from this host's subscription broker, or the
destination differs. Equal broker tokens mean the same transport, including different adapters. One host may mix
brokers across destinations. Neither warning fails startup nor changes readiness. A `none` module contributes no
route, externalized event, read, comparison or listener warning (INV-2). Implements D-22, D-24, D-34, D-118 and D-200.

- AC-VAL-05 (M1.5): Internal readiness warns by default on a host API versus internal descriptor major mismatch.
- AC-VAL-06 (M2.4): The provider serves the handshake as JSON with `formatVersion` 1, `module`, `apiVersion` and
  `events`; an unexposed module has no handshake route.
- AC-VAL-07 (M2.4): External readiness warns on a host API versus handshake endpoint API major mismatch.
- AC-VAL-10 (M2.4): An unreachable handshake endpoint logs TL0015 without making an otherwise-ready host unready.
- AC-VAL-11 (M2.4): Handshake endpoint responses 401 and 403 each log TL0015 without changing readiness.
- AC-VAL-12 (M2.4): A handshake endpoint response 404 logs TL0015 without changing readiness.
- AC-VAL-13 (M2.4): A 5xx response, unreadable or oversized body, wrong module, or unsupported `formatVersion`
  logs TL0015 alone without making an otherwise-ready host unready.
- AC-VAL-15 (M8.7): Closing during a slow handshake stops the check; no TL0015 or TL0023 follows close.
- AC-VAL-16 (M11.6): The handshake reports null transport or an object and each published type's effective
  destination and broker per destination. No transport, omitted type, another broker or another destination logs
  TL0078 once per listened event, including repeated checks. Matching reports, including Kafka adapter versus
  Cloud Stream Kafka binder, produce no warning; the broker token is a family, and AC-EVT-39 covers delivery between
  the adapters of each family. Mixed-broker publishers report each correctly; a listener using
  another broker for one subscription gets exactly one warning for that event. Failed reads log TL0015 alone.
  Startup and readiness are unaffected; R-EXT-03 timeouts and D-118 apply, with no TL0078 after close starts.
- AC-VAL-17 (M11.6): A `none` module has no handshake route, adds no event to any handshake, and its listeners cause
  no read, comparison or TL0078, even with event descriptors and classes present (INV-2).
- AC-VAL-18 (M11.6): An external publisher with no contracts is checked through a client built from its `remote.*`
  settings with R-EXT-03's timeouts and authentication hooks.


### R-VAL-05 — Running topology status

The Topolith actuator endpoint reports running module modes, restart-pending status and refresh failures as required
by D-11 and D-14; D-35 fixes the endpoint shape. Its `audiences` section reports each audience's source path and, for
a gateway, each module's client prefix, resolved source prefix, target (in-process, loopback, URL or service id) and
resolved filters; a `none` module is listed as not served (R-AUD-03, D-143). Consumers of the table use the resolved
source prefix. No configuration for other gateways is generated in 0.1.0. Implements INV-4 and INV-9. With no listed
audiences, `audiences` is an empty object; source paths are reported even without the optional gateway module on the
classpath. Refresh criteria are AC-MODE-13, AC-EXT-22, AC-EXT-23 and AC-EXT-24; audience reporting is covered by AC-
AUD-25.

The endpoint also reports each module's effective mode origin. It reports the generated file and available
location when it wins, or the overriding source and its available location/name. Topology resolution captures
both the running mode and its origin, including for a host without the generated resource. A refresh requesting
a different mode leaves the running origin in place (R-MODE-05). R-TOPO-04 defines packaged conflicts and outside
overrides (D-217, D-242, D-248).

- AC-VAL-08 (M1.5): The actuator endpoint reports the running mode of each known module.
- AC-VAL-19 (M14.4): Each reported running mode includes its effective origin, for generated, packaged, default,
  command-line, system-property, environment-variable and test-property sources, and filesystem ConfigData overrides.
  When the first endpoint lookup follows a refresh requesting a mode change, it reports the running mode's origin.
