# 18 — Topology as configuration

This file specifies the topology file, generated host resource, build checks and runtime property source.
Mode resolution remains in `11-modes-activation.md`; recorded topology and drift remain in `16-aot.md`.

## Rules

### R-TOPO-01 — Topology file

`topology.yml` at the Maven multi-module root describes the deployables; `topolith.topology.file` overrides its
location. The root contains `version: 1` and a `deployables` map. Each deployable has a `modules` map and may declare
`service-id`, `url` and `port`. A service id defaults to the deployable name. Module ids and settings mirror
`topolith.modules.<id>.*`: a mode string is shorthand for `{mode: <mode>}`, and a module map contains `mode`, optional
boolean `expose`, and optional `service` or `remote`. Modes follow R-MODE-01; `expose` maps to `expose.enabled`.
`remote` contains `url` or `service-id` for a service outside this file. `service` and `remote` are mutually exclusive;
`remote.url` and `remote.service-id` are mutually exclusive (D-244).

For an external module, `service: <deployable>` resolves to `remote.url` when that deployable declares `url`, or to
`remote.service-id` using its explicit service id or deployable name otherwise. A URL reference checks the target's
module. A discovery reference checks the module on every listed deployable sharing the resolved id (D-249). Each
checked deployable must run the module as `internal` with `expose: true` (R-TOPO-03).
URL placeholders are retained for runtime resolution.
For example, a deployable URL `${PAYMENT_URL}` produces that placeholder as the external module's `remote.url`.
The optional deployable `port` is an integer from 1 through 65535. It supplies metadata for serving outputs and
does not set the host's server port.

The file holds topology: modes, exposure and service locations. It does not hold timeouts, retries, circuit breakers,
audiences or their gateway settings, credentials, or other host configuration. Those remain in host configuration.
Unknown keys, including these misplaced settings, fail R-TOPO-03. Implements D-215 and D-244.

- AC-TOPO-01 (M14.2): The parser reads version 1, deployables with optional service id, URL and port, and module maps
  with mode, expose and remote settings; mode-string shorthand has the same model as the equivalent map.
- AC-TOPO-02 (M14.2): A discovery-based `service` resolves to the target's explicit service id or its deployable name
  by default. A group sharing that id resolves successfully when all members serve every referenced module.
- AC-TOPO-03 (M14.2): A target URL produces `remote.url` with its placeholder unchanged; an outside service's explicit
  `remote.url` or `remote.service-id` needs no deployable entry. The file path override selects the requested file.

### R-TOPO-02 — Host generation

`topolith:generate`, bound to `process-classes` when the host configures the goal, selects `topolith.deployable`,
defaulting to the host's Maven artifact id. It validates the file and selected deployable (R-TOPO-03), then writes
`META-INF/topolith/topology.properties` directly beneath `${project.build.outputDirectory}` (D-245).
The resource reaches the host JAR, tests and AOT processing before they consume
configuration. It contains the selected deployable's flattened `topolith.modules.<id>.*` keys, with `service`
resolved as R-TOPO-01 specifies, and metadata `topolith.topology.deployable` and `topolith.topology.sha256` (the
lowercase SHA-256 of the topology file's bytes). It contains no timestamp; identical input and selection produce
identical bytes on repeated generation (D-244).

A `none` module produces only its `mode` key, even when its file entry includes other settings; it contributes no
generated exposure or remote key (INV-2). Other deployables' settings and deployable-level URL, service id and port
are not host properties. A host without the goal gets no generated resource and retains its existing configuration.
The generated module settings are ordinary environment properties before AOT; R-AOT-01 records the settings it
already owns and applies TL0063 drift checks unchanged (INV-9, D-170, D-188). A runtime URL remains a runtime setting.
The default file is `topology.yml` in `session.getTopLevelProject().getBasedir()`; `topolith.topology.file` overrides
it. Checks see the host's own compiled descriptors and its runtime dependency class path (D-245).
Implements D-216, D-244 and D-245.

- AC-TOPO-06 (M14.3): The configured goal runs in `process-classes`, selects the artifact id by default or the
  `topolith.deployable` override, and writes the generated resource into the host's build output directory for the
  JAR, tests and AOT; a host without the goal is unchanged. A module descriptor in the host's own output directory
  is discovered: listing it as internal passes TL0087, and leaving it unlisted fails TL0086.
- AC-TOPO-07 (M14.3): Generated properties flatten the selected module map, resolve service references and include
  the selected name and file hash; a second identical goal request writes identical bytes, with no other deployable's
  settings and no non-mode keys for a `none` module.

### R-TOPO-03 — Build checks

The goal fails the build with a diagnostic naming the file, deployable and module where applicable, and an actionable
fix. The following checks run before a resource is emitted (D-216, D-243):

- TL0085: an unreadable or malformed file, unsupported version, unknown key, duplicate mapping key (including a
  duplicate deployable name), YAML merge key, invalid schema/value, or a selected deployable absent from the file.
  Fix the file or selection. Replace YAML merge keys (`<<`) with explicit entries at the named mapping location.
  Anchors and aliases are supported without merge keys. Invalid values include missing `mode`, invalid mode,
  non-boolean `expose`, and conflicting location forms.
- TL0086: a module known from either a module or API descriptor on this host's class path is missing from the selected
  deployable's module map. List its mode explicitly; even a standalone host using the goal must list it (INV-3).
- TL0087: a listed module has neither descriptor on this host's class path, or is `internal`/`loopback` without its
  module descriptor. Correct the id or add the required artifact; these are the build-time TL0016/TL0002 conditions.
- TL0088: `service` names an absent deployable, its URL target does not serve the module internally and exposed, or
  any listed member of its resolved discovery id does not serve the module internally and exposed (D-249). Correct
  the service reference or the mode and exposure of each offending deployable.
- TL0089: an internal module's descriptor `requires` a module whose selected mode is `none`. Enable that required
  module in this deployable or remove the dependency.

File/schema and service-reference checks read only the file and cover all its deployables. Descriptor checks use
only the selected host's class path; no check reads or waits for another deployable's build. Other runtime validation
remains in the existing mode and external-setting rules. Without the generated resource, missing modes still fail
startup with TL0001 under R-MODE-01; the goal moves the explicit-list check to build time where it runs.

- AC-TOPO-04 (M14.2): Unreadable/malformed YAML, unsupported version, unknown keys at every schema level, duplicate
  deployable/module keys, YAML merge keys at any depth, invalid schema or mode, absent mode, non-boolean expose,
  a port outside 1 through 65535, conflicting `service`/`remote` or URL/service-id, and a selected deployable
  absent from the file fail with TL0085 and a fix. A merge-key diagnostic names the containing mapping.
- AC-TOPO-05 (M14.2): An unknown service target, a target missing the module, and a target with that module external,
  loopback, none or unexposed each fail with TL0088 naming the caller, module and target with a fix. A referenced
  discovery id with any such member fails with TL0088 naming the reference, shared id and every failing deployable.
- AC-TOPO-08 (M14.3): A known module missing from the selected map fails with TL0086, for both module-descriptor and
  API-only discovery, including a standalone host; listing it explicitly as `none` satisfies this check.
- AC-TOPO-09 (M14.3): A listed id without either descriptor fails with TL0087 in every mode; an API-only module set
  internal or loopback also fails TL0087, naming the missing implementation and a fix.
- AC-TOPO-10 (M14.3): An internal module requiring a `none` module fails with TL0089 naming both modules and the
  deployable; a required internal or external module passes this check.
- AC-TOPO-11 (M14.3): File-only checks also reject invalid other deployables; class-path checks inspect only the
  selected host, and generation succeeds without any other host's build output.

### R-TOPO-04 — Runtime source, conflicts and origins

An `EnvironmentPostProcessor` enumerates every `META-INF/topolith/topology.properties` on the application class
path before topology resolution and AOT processing. It accepts one copy under the main application class's code
source or in an exploded class-path directory. If the main class is under `BOOT-INF/classes/` or `WEB-INF/classes/`,
the outer root of that same executable archive is also host-owned. Match the decoded archive path for Boot's
`jar:nested:` and standard `jar:file:` URLs. Copies in other archives, including nested dependency jars, are
foreign. Any foreign copy or multiple host-owned copies fail with TL0091 naming every origin. Without a main
application class, a sole jar copy also qualifies. In a native image, a sole embedded `resource:` copy qualifies
after build-time AOT ownership validation. Multiple copies still fail with TL0091 and runtime settings drift is
checked with TL0063. Reuse an existing generated source only when its origin matches the selected resource (D-247).

Use the same executable-archive origin check for module descriptors. An outer-root descriptor in the main class's
Boot executable JAR or WAR uses the classes root for module configuration under R-CONF-01 (D-270).

When the post-processor finishes, the generated source sits below every other source except the module configuration
sources (R-CONF-01) and `defaultProperties`. The processor inserts it directly above `defaultProperties`, or last
when that source is absent, before inserting module configuration sources. Boot's
`DefaultPropertiesPropertySource.moveToEnd` keeps `defaultProperties` last. `applicationInfo` carries no
`topolith.*` keys (D-241). Default properties supplied through `SpringApplication.setDefaultProperties` count as
packaged configuration for the conflict check below.

For each generated key, inspect every loaded packaged source that sets it, excluding the generated source
itself by identity. For ConfigData's `OriginTrackedMapPropertySource`, use `PropertySourceOrigin.get(source, key)`
and unwrap its underlying origin to `TextResourceOrigin`; unwrap the resource's `OriginTrackedResource` wrappers
through `getResource()`. An underlying `ClassPathResource` is packaged. This includes class-path
`application.yml`/`.properties`, active profile-specific files and class-path `spring.config.import` resources.
An underlying filesystem resource is outside, including files loaded by `spring.config.location` or
`spring.config.import`. Command line, system properties, environment variables and test property sources
(`@TestPropertySource`, `properties=` or `@DynamicPropertySource`) are outside. `defaultProperties` is the explicit
packaged exception to this resource-origin discriminator (D-241, D-242).

A packaged value disagreeing with a generated key fails startup with TL0090, naming the key, both values, both
origins and a fix. Check each packaged source even when an outside source overrides it. Compare resolved values,
applying R-MODE-01's mode normalization (D-242). Compare partially resolved text when both sides have unresolved
placeholders. Defer when only one side is unresolved or a resolver throws without returning partially resolved
text, including on a cycle. Install the source in Spring Cloud's nested bootstrap context and defer validation in
its dedicated environment. Validate the main application's environment after ConfigData even if a host property
source is named `bootstrap`. Recheck before topology resolution for activation and AOT, including late properties
(D-248).

Outside sources win according to Boot's ordering. The actuator reports each running mode's origin as captured
during resolution, preserving source identity and available file/line or property-source information (R-VAL-05).
Topology remains fixed at context refresh, or at build time under AOT (INV-9).

Without a generated resource there is no generated source or packaged-conflict check. R-MODE-01 and R-CONF-01 still
apply. A `none` module gets no generated key beyond `mode` and contributes no activation (INV-2).
Implements INV-4, D-217, D-241, D-242, D-247 and D-248.

### R-TOPO-05 — Kubernetes Service and Helm values

With `<kubernetes>true</kubernetes>` or `-Dtopolith.kubernetes=true`, `topolith:generate` also emits two YAML files
under `${project.build.directory}/topolith/` for the R-TOPO-02 selection. The option defaults to `false`. A selected
deployable serves when at least one of its modules is `internal` with `expose: true`. For a selection that serves
no modules, generation with the option on removes both of its stale output files if present (D-218, D-251).
Whatever the option is set to, and before the topology file is read, the goal also deletes the selected deployable's
two files from an earlier build, unless the name fails the label-value rule below (D-253).

`kubernetes/<deployable>-service.yaml` contains a Kubernetes `v1` `Service` named by the resolved service id, even
when the deployable declares a URL. Its `app.kubernetes.io/name` selector uses the deployable name when the service
id is unique. When multiple deployables resolve to the same id, every serving member emits an identical Service
with that id as the selector value. The adopter labels the group's pods with this shared value (D-251).
The Service has one TCP port named `http` with `port` and `targetPort` both set to the deployable's port, or 8080
when omitted. With Kubernetes output on, every deployable in the selected deployable's service-id group must
resolve to the same port; other groups are not checked. A mismatch fails the goal with TL0092 naming the service id
and every member and its resolved port (D-251, D-253).
The goal emits no chart, Deployment, Ingress or probe configuration (D-218).

Validate the Service name as a DNS-1035 label before emitting it. The label has one to 63 lowercase ASCII letters,
digits or hyphens, starting with a letter and ending with a letter or digit. With the option on, the selected
deployable name and any emitted selector must be valid Kubernetes label values. A label value is empty or has at
most 63 ASCII alphanumerics, hyphens, underscores or dots, with alphanumeric ends when nonempty. Check the selected
deployable name even when the selector uses a shared id or the deployable serves no modules. An invalid name or
value fails the goal with TL0092 naming the deployable, offending value and rule (D-252).

`helm/<deployable>-values.yaml` contains the nested `topolith.modules` map with exactly the selected deployable's
generated module settings and their resolved values (R-TOPO-02). It omits topology metadata. A `none` module has
only `mode` (INV-2). Both files quote all string keys and values and retain numeric Service ports. They have
deterministic ordering and no timestamps.

### Acceptance criteria (R-TOPO-04 and R-TOPO-05)

- AC-TOPO-12 (M14.4): A real Boot startup sees the generated source immediately above `defaultProperties`, or last
  without defaults, below all other relevant sources; its module keys reach Topolith's topology resolution.
  A child sharing an environment reuses the source only for the same owned resource.
- AC-TOPO-13 (M14.4): Differing packaged application YAML/properties, active profile files, class-path imports and
  default properties each fail startup with TL0090 naming the key, both values and origins and a fix, including
  when an outside value overrides the conflict; the generated source never conflicts with itself. In a Cloud
  bootstrap startup, disagreement in the main application's resolved values still fails. A host property source
  named `bootstrap` does not bypass the check.
- AC-TOPO-14 (M14.4): Equal packaged/default values start, including normalized equal modes and resolved equal
  placeholder values; a file that is not loaded contributes no conflict. Equal generated and packaged values
  also pass Spring Cloud bootstrap and ConfigData refresh with the placeholder resolved in the main application.
  A circular placeholder defers the comparison without a resolver exception or TL0090 from the comparison.
- AC-TOPO-15 (M14.4): Command-line, system-property, environment-variable and test-property overrides win in Boot's
  order, as do filesystem files loaded by location or import; R-VAL-05 reports their effective mode origins.
  A late `@DynamicPropertySource` mode override wins at activation only for modules without module configuration
  resources (D-266, AC-CONF-11). A late `@DynamicPropertySource` value can still resolve a packaged comparison before
  activation. Disagreeing resolved URLs and service ids fail with TL0090.
- AC-TOPO-16 (M14.4): A host without the generated topology resource adds no generated source or generated-source
  conflict check. It still raises TL0001 for a missing known module's mode. Its existing packaged settings pass
  without a generated-source conflict check. Module files still load under R-CONF-01, including from the classes
  root with an outer-root descriptor in an executable JAR or WAR. TL0093, TL0094 and TL0096 still apply.
  A dependency-only jar copy, a host copy and dependency jar in either class-path order, or two exploded
  copies fail with TL0091 naming every origin. A sole host jar or exploded copy is accepted, including split class
  and resource roots. A sole outer-root copy in the host's executable JAR or WAR is accepted with Boot's nested URLs
  or a standard jar URL.
  A nested dependency copy fails with TL0091 whether or not an outer-root copy exists. With no main application
  class, one jar or exploded copy is accepted and two copies fail. Native startup accepts one embedded copy and
  rejects multiple copies with TL0091.
- AC-TOPO-17 (M14.4): AOT processing reads the generated file's settings and records the R-AOT-01 topology; unchanged
  JVM AOT startup passes and changing a recorded mode, expose or service id from the file fails with TL0063 naming
  the recorded and runtime values. Runtime URLs retain R-AOT-01's runtime behavior. A late placeholder that resolves
  to a packaged disagreement fails with TL0090 during AOT processing.
- AC-TOPO-18 (M14.4): A generated `none` entry has only its mode key and causes no bean, auto-configuration, entity,
  repository, migration, route, listener or scheduled-task activation, including when its implementation is present.
- AC-TOPO-19 (M14.5): `topolith:report -Dtopolith.target=<deployable>` reads that deployable from the same topology
  model as generation, treats its internal peers as co-located, and requires the moved module to be internal
  (TL0088). Omitting the target preserves both reports byte for byte. An invalid target fails the goal with TL0085
  or TL0088 and writes both version 1 outputs with a path-free diagnostic, any independently known recording
  scope and empty findings. The tooling overload accepts a separate target value and preserves the four-component
  `Options` pattern (R-REP-01, R-REP-03, D-246, D-250).
- AC-TOPO-20 (M14.5): `samples/topology.yml` drives monolith, hybrid, payment-host, gateway and payment-service;
  their application YAML retains the other settings, and sample suites, native CI and the mode matrix pass.
- AC-TOPO-21 (M14.5): The docs site explains the file, goal, conflicts and overrides, and CHANGELOG records the feature.
- AC-TOPO-22 (M15.1): With the option off, a fresh build generates no Kubernetes or Helm output. With the option on,
  only the selected serving deployable gets both files. A selected deployable exposing no internal module gets no
  files and any stale pair for it is removed.
- AC-TOPO-23 (M15.1): Parsed Service YAML matches the selected deployable's resolved name, including explicit ids
  and URL targets, and its default or explicit HTTP port. Unique ids select by deployable name and shared ids emit
  identical Services selecting by service id. The Service is the only Kubernetes resource generated.
- AC-TOPO-24 (M15.1): Parsed Helm YAML matches the generated module settings including a `none` entry with only
  `mode`, and contains no topology metadata. Repeated generation with identical input yields identical bytes.
- AC-TOPO-25 (M15.1): With the option on, an invalid selected deployable name, Service name or selector value
  fails with TL0092 naming the deployable, offending value and violated rule. The selected deployable name is
  validated even for a shared id. Differing resolved ports in the selected deployable's shared service-id group fail
  with TL0092 naming the id and every group member and its port; a mismatch in another group does not fail the
  selection (D-253). The goal deletes the selection's stale pair before reading the file, whatever the option is set
  to, and skips that delete for a name that fails label-value validation.
- AC-TOPO-26 (M15.1): The serving sample hosts generate both files. The payment Service name matches the hybrid
  host's remote service id when it uses discovery. If the sample uses a URL, document the reason.
