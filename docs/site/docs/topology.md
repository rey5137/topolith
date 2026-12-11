# Topology as configuration

A `topology.yml` file describes where modules run and how hosts reach them. The samples share one file:

<!-- snippet: samples/topology.yml#sample-topology -->
```yaml
version: 1
deployables:
  monolith:
    modules:
      user: {mode: internal, expose: true}
      payment: internal
      inventory: {mode: internal, expose: true}
  hybrid:
    modules:
      user: {mode: internal, expose: true}
      payment: {mode: external, service: payment-service}
  payment-host:
    modules:
      payment: internal
      user: none
  gateway:
    modules:
      user: loopback
      payment: internal
  payment-service:
    # The hybrid sample can call a locally running payment service without a discovery registry.
    url: http://localhost:8081
    port: 8081
    modules:
      payment: {mode: internal, expose: true}
```

## File format

Set `version: 1` and list hosts or standalone services under `deployables`. Each deployable has a `modules` map
keyed by module id. Give each module a [mode](modes.md), either as a string or as a map with `mode` and
optional `expose`. To use a deployable as a `service` target, list the same module as `internal` with
`expose: true` there.

For an external module, `service` uses the target's `url` if present. Otherwise, it uses the target's
`service-id` or its deployable name for discovery. Every deployable in the file sharing that discovery ID
must run each module referenced through it with `mode: internal` and `expose: true`. A deployable with a URL
joins a discovery group only if it also declares a `service-id`. If a group member cannot serve the module,
the build fails with `TL0088` and names each member to fix. Manage registry members outside the file in your
deployment configuration.

To reach a service outside the file, use `remote` with exactly one of `url` or `service-id` in place of
`service`. URL placeholders such as `${PAYMENT_URL}` are resolved at runtime. A deployable's optional `port`
is metadata. Set the listening port with `server.port` in Spring Boot configuration.

YAML merge keys (`<<`) fail with `TL0085` at the containing mapping. Write the entries explicitly. Anchors
and aliases work without merge keys.

Keep timeouts, retries, circuit breakers, audiences and credentials in Spring Boot configuration.

## Generate a host's configuration

Bind `topolith:generate` in each deployable's Maven POM. The goal runs at `process-classes`, validates the file
and checks the selected deployable against that host's classpath. The monolith configures it this way:

<!-- snippet: samples/hosts/monolith/pom.xml#topology-generate -->
```xml
<plugin>
    <groupId>io.github.rey5137</groupId>
    <artifactId>topolith-maven-plugin</artifactId>
    <version>${project.version}</version>
    <configuration>
        <deployable>monolith</deployable>
        <topologyFile>${project.basedir}/../../topology.yml</topologyFile>
        <kubernetes>true</kubernetes>
    </configuration>
    <executions>
        <execution>
            <goals>
                <goal>generate</goal>
            </goals>
        </execution>
    </executions>
</plugin>
```

The goal looks for `topology.yml` at the top-level Maven project by default. Use `topolith.topology.file`
or the plugin's `topologyFile` setting for another path. Selection defaults to the artifact id. Set
`topolith.deployable` or the plugin's `deployable` when the names differ.

Run through `process-classes` or a later lifecycle phase to generate
`META-INF/topolith/topology.properties` in the host's classes directory. Maven includes it in the JAR and
makes it available to tests and AOT processing. Hosts can also continue to declare modes directly in Spring
Boot configuration without binding the goal.

Topolith accepts a single generated file from the main class's code-source root in a JAR or from an exploded
classpath directory, including when the test main class and the generated file are in separate output directories.
For an executable Boot JAR or WAR, the outer archive root also qualifies when it contains the main class under
`BOOT-INF/classes/` or `WEB-INF/classes/`. A generated file in a dependency JAR, including a nested dependency,
causes [TL0091](diagnostics.md#topology-diagnostics). Multiple eligible copies also cause this startup error.
The error lists every origin. In an exploded multi-module run, a sibling module's output directory also counts
as a host location. Packaging that sibling in a dependency JAR makes its copy foreign.

## Packaged conflicts and outside overrides

If an application YAML or properties file on the classpath disagrees with a generated key, startup fails
with [TL0090](diagnostics.md), naming both values and their origins. The same check covers active packaged
profiles, classpath imports and Spring Boot default properties. Remove the duplicate property or make its
value match. A packaged conflict fails even when an outside source overrides it. With Spring Cloud bootstrap,
Topolith checks packaged values in the main application after ConfigData loads. It checks again before resolving
topology so values supplied later by tests can resolve placeholders.

Command-line arguments, system properties, environment variables, filesystem configuration and test
properties override generated values in Spring Boot's usual order. The generated source sits directly above
`defaultProperties`, or last when defaults are absent. Inspect `/actuator/topolith` to see
each module's running mode and its origin, including the generated file or the overriding property source.
Modes are fixed at context refresh, or at build time under AOT. A refresh that requests a different mode
preserves the running mode's origin.

## Report on a target deployable

Run the [extraction report](guide/extraction-report.md) against a compiled host. With the sample reactor
[installed](guide/getting-started.md#5-running-monolith-vs-hybrid), assess a move from the monolith to the
sample payment service with:

```bash
./mvnw -pl samples/hosts/monolith process-classes topolith:report \
  -Dtopolith.module=payment -Dtopolith.target=payment-service
```

`topolith:report -Dtopolith.target=<deployable>` uses the same topology file as generation. An unknown target
fails with TL0085. A known target that omits the moved module or gives it a mode other than `internal` fails
with TL0088. See the [topology diagnostics](diagnostics.md#topology-diagnostics) for fixes.
Internal peers in the target are co-located with that module.
Other peers are remote. Without a target, the report uses the current host's peer placement.

## Kubernetes Service and Helm values

Enable Kubernetes output with `<kubernetes>true</kubernetes>` in the Maven configuration shown above or
`-Dtopolith.kubernetes=true` on the command line. It defaults to off. When enabled, `topolith:generate`
writes these files under `target/topolith/` (or `${project.build.directory}/topolith/`):

- `kubernetes/<deployable>-service.yaml` defines a Kubernetes Service.
- `helm/<deployable>-values.yaml` provides the generated `topolith.modules` settings for your Helm chart.
  The fragment omits topology metadata. A `none` module has only its mode, and identical inputs produce identical files.

The goal writes both files only for the selected deployable if it has an `internal` module with `expose: true`.
If the selected deployable exposes no internal module, the goal removes its stale Service and values files.
Before it reads `topology.yml`, the goal always deletes the selected deployable's two files from an earlier build,
whether the option is on or off, so a failed build or a switched-off option leaves no stale pair in `target/`.

The Service name is the resolved `service-id`, which defaults to the deployable name, even for a deployable
with a URL. When callers use discovery, this name matches their generated `remote.service-id`.
The Service exposes a single TCP port named `http`. Its `port` and `targetPort` both use the deployable's
`port` (1–65535, default 8080). Set `server.port` to match the target port.

In your Deployment manifest, set `spec.template.metadata.labels` so `app.kubernetes.io/name` matches the
Service selector. For a unique service id, use the deployable name. If multiple deployables resolve to the
same service id, each serving member emits the same Service and the selector uses the shared service id.
Label all serving pods in that group with the shared value and use the same port for every member (D-251).
You supply the Deployment, Helm chart, Ingress and probes.

[TL0092](diagnostics.md#topology-diagnostics) identifies an invalid DNS-1035 Service name, an invalid
Kubernetes label value (including the selected deployable name), or differing resolved ports within the
selected deployable's shared service id (other groups are not checked). The selected deployable name is checked even if it exposes no module or uses a shared selector (D-252).

The sample emits a Service named `payment-service`, which matches the hybrid host's discovery service id.
The default sample topology uses a fixed URL so the hybrid host can call a locally running payment service
without a discovery registry.
