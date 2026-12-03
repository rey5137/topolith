# Troubleshooting

Start with the `TLnnnn` code in the startup failure: every code is listed in the [diagnostic codes](../diagnostics.md)
with its fix. This page groups the most common first-run problems by what you see.

## The host does not start

### "No valid mode" for a module (`TL0001`)

A host must state a mode for every module whose API or module JAR is on its classpath. Add
`topolith.modules.<id>.mode` set to `internal`, `external`, `loopback` or `none`. Only the module named by
`topolith.standalone` defaults to `internal`. See the [configuration reference](configuration.md).

### Internal mode, but the implementation is missing (`TL0002`)

The host sets `internal` for a module whose `<id>-module` JAR is not on the classpath. Add the `<id>-module`
dependency, or switch the module to `external` or `none`. A module with only an `<id>-api` JAR cannot run `internal`.

### External mode without a client (`TL0026`)

Any host with an `external` module needs `org.springframework.boot:spring-boot-starter-restclient` on its classpath.
Add it. The same code appears when the contract has no `@HttpExchange` mapping.

### Service id without discovery (`TL0009`)

`remote.service-id` needs Spring Cloud LoadBalancer: add `org.springframework.cloud:spring-cloud-starter-loadbalancer`
(and `topolith-spring-cloud` for live refresh). Or set `remote.url` instead; set exactly one of the two.

### Several event transports (`TL0073`)

When more than one transport is on the classpath (for example Kafka and AMQP), set `topolith.events.transport`
explicitly. Topolith never picks one for you. See [Events](../events.md).

### Descriptor errors at compile time (`TL0013`)

The annotation processor needs `-Atopolith.apiVersion=${project.version}` on the compiler plugin, in both the `-api` and
`-module` builds. See [Getting started](getting-started.md#3-configure-the-annotation-processor).

## A call fails at run time

### A call to an external module answers 404 or throws `ModuleUnavailableException`

A bare 404 (or 401, 403, 405, 415) that carries no Topolith problem body and no `Topolith-Module` header is treated as
"module unavailable", because it did not come from the module. Check that:

- `remote.url` points at the host that serves the module and not at a gateway or another application;
- the provider sets `topolith.modules.<id>.expose.enabled=true`; routes are not exposed by default, so an unexposed
  module answers 404 (see [External mode](../external-mode.md#exposing-a-module));
- the provider runs the module `internal`, not `none`.

### Handshake warnings in the log (`TL0015`, `TL0023`)

At readiness the host reads `GET /<id>/.topolith/handshake` from each remote provider. These are warnings and the host
stays up:

- `TL0015`: the provider's handshake could not be reached or read. Check the URL, that the provider is running and that
  its module is exposed.
- `TL0023`: the major `api-version` of your `-api` JAR differs from the provider's. Align the API JAR with the module
  version.

See [External mode](../external-mode.md#version-readiness).

## Still stuck

- Run `GET /actuator/topolith` (with Actuator and the endpoint exposed) to see the topology the host resolved.
- Compare your setup with the [samples](../samples.md) and the [worked example](worked-example.md).
- Open an issue at <https://github.com/rey5137/topolith/issues>.
