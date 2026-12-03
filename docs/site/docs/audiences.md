# Gateway audiences

An audience groups a module's plain Spring MVC handlers for clients such as mobile and partner applications.
A host can serve those handlers directly, gateway them, or gateway several audiences on one server. Audience
annotations, configuration, matchers and the placement test helper are **`@Incubating`** in 0.1.

## Declare handlers

Use `io.github.rey5137.topolith.contract.Audience` on a module-owned handler method, controller class or controller
package's `package-info.java`. Method declarations replace class declarations, which replace package declarations;
`@Audience({})` opts out. An interface method declaration applies unless the implementing method supplies its own
`@Audience` declaration.
Names start with a lowercase letter, contain lowercase letters, digits and single separating hyphens, and are at most
63 characters. A handler may serve several audiences; `Audience.REQUEST_ATTRIBUTE` holds the selected name.

The sample's `UserAudienceController` combines `@RestController` with `@Audience({"mobile", "partner"})`.
Its `@GetMapping("/token")` handler takes `@RequestHeader("Authorization") String authorization` and returns that
value unchanged, so both audiences expose the same token echo handler.


Audience handlers must be separate from contract methods: placing `@Audience` on a contract method fails with TL0049.
A mixed controller may contain both kinds of method, but its type-scoped advice, binders and CORS apply to both.
Audience errors use the module's own Spring advice; they do not receive contract problem translation, context headers
or contract-call observation. Add applicable advice for `ModuleUnavailableException` when a handler calls contracts;
missing advice logs TL0061. The annotation processor records audience names in the module descriptor, and startup
checks descriptor/class agreement (TL0060).

## Configure source paths and gateways

A host lists each audience under `topolith.audiences.<name>` and supplies its required `path`. Internal and loopback
modules map handlers at `<path>/<module id><handler path>`, independently of contract exposure. External and `none`
modules contribute no local audience handlers. The source module-id segment is fixed;
Unlisted audiences have no mappings. `topolith.audiences.<name>.modules.<id>.path` is reserved and fails with TL0054.

The [gateway sample](samples.md#gateway-host) uses this configuration:

<!-- snippet: samples/hosts/gateway/src/main/resources/application.yml#gateway-audiences -->
```yaml
topolith:
  modules:
    user:
      mode: loopback
    payment:
      mode: internal
  audiences:
    mobile:
      path: /source/mobile
      gateway:
        enabled: true
        path: /api/mobile
        filters:
          - AddResponseHeader=X-Audience, mobile
    partner:
      path: /source/partner
      gateway:
        enabled: true
        path: /api/partner
        filters:
          - AddResponseHeader=X-Audience, partner
```

A gateway host adds `topolith-spring-cloud-gateway`, `spring-cloud-starter-gateway-server-webmvc` and
`spring-boot-starter-restclient`, using the [platform BOM](guide/getting-started.md#1-import-the-platform-bom). This is a servlet gateway;
reactive hosts cannot enable it (TL0028), nor list an audience that an internal or loopback module declares. A missing dependency fails with TL0056. No configuration for another
kind of gateway is generated.

Enable each gateway with `gateway.enabled=true`. Its `gateway.path` defaults to the audience source path;
`gateway.modules.<id>.path` defaults to `<gateway.path>/<id>`. Client prefixes must not overlap source or contract
prefixes, so set a distinct gateway path when serving local audience handlers, as above. Paths must be literal,
nonblank and start with `/`; overlapping or pattern-containing paths fail with TL0053. A module override must name a
served module declaring that audience (TL0055). Disabled gateways do not read their other gateway settings.

For each declaring module, the gateway rewrites the client prefix to the resolved source prefix:

| Module mode | Gateway target |
|---|---|
| `internal` | In-process servlet dispatch to the module's audience handler. |
| `loopback` | HTTP to this host, with the module's loopback latency and faults. |
| `external` | The module's `remote.url` or LoadBalancer `remote.service-id`, with its connect/read timeouts. |
| `none` | No gateway route; actuator reports the module as not served. |

An `external` module's provider host runs the module `internal`, with the same audience listed at the same path as the
gateway host (`topolith.audiences.<a>.path`), since the route sends to `<remote.url><audience path>/<module id>/...`.
The provider needs no gateway and no loopback key. A different path answers 404. The provider sees its own authority as
`Host`, not the client's.

HTTP targets follow no redirects. Timeouts answer 504, other transport failures 502, and no service instance 503.
Contract-client retries and circuit breakers do not apply to gateway routes; configure gateway filters when needed.
Audiences have separate routes, filters and security chains, sharing the server port, forwarded-header strategy,
SCG settings and rate-limiter backing store. Audience settings are fixed at refresh and for AOT builds.

## Filters and bodies

`gateway.filters` and `gateway.modules.<id>.filters` are lists of SCG Server MVC shortcut entries. Filters run in
list order: audience list first, then module list. YAML lists preserve shortcuts containing commas. Custom filters
can be registered through SCG's `SimpleFilterSupplier`; compile multi-argument shortcuts with `-parameters`.
Body filters that take functions need an adopter-supplied named filter. An unresolved or ambiguous name fails with
TL0057, even when every module declaring the audience is `none`. Built-ins that choose the outbound URL (`Uri`, `RequestHeaderToRequestUri`) fail startup with TL0058 on every
gateway route, because Topolith's target decides the hop in every placement.

`gateway.max-body-size` is a nonnegative data size, default **256KB (256 KiB)**. It bounds bodies buffered by filters,
including chunked bodies: an oversized request answers 413 and an oversized response 502 before the filter sees it.
An unbuffered request streams; an unbuffered loopback/external response streams. The internal servlet target captures
its whole response in memory outside this limit. Internal targets reject multipart requests with 415 and asynchronous
handler return types at startup with TL0062; asynchronous processing started at runtime answers 502.

Internal targets run the audience security chain on `FORWARD`; excluding that dispatcher type from
`spring.security.filter.dispatcher-types` fails with TL0059. The JDK HTTP client's `Host` handling is a documented
placement difference: an internal forward preserves a custom `Host`, while the HTTP hop derives it from the target URI.

## Bypass gate and authentication

Direct client requests to a gatewayed audience's source paths answer 404. Internal dispatches and keyed loopback
hops can reach those handlers. The per-start loopback key is private to the host, client key headers are stripped,
and the key is never an external-host trust mechanism. A non-root `spring.mvc.servlet.path` works for gateways: the
client path, the source path and the 404 gate are all resolved within it. A host serving an audience without gatewaying it accepts
direct audience requests.

For proxied hosts, pass the client's `Authorization` header through and validate the token as an OAuth2 resource
server at each host, protecting routes with its `AudienceRequestMatcher`. Each matcher exposes its audience name;
select the matching bean for each security chain. On the gateway host, the bean
`topolithAudienceGatewayRequestMatcher.<audience>` matches every served client prefix of that audience, including a
`gateway.modules.<id>.path` override, so the gateway chain passes it to `securityMatcher` and needs no hand-copied prefixes; the downstream host uses
`topolithAudienceRequestMatcher.<audience>` for the source path. Both match within `spring.mvc.servlet.path`.

A host route, another `RouterFunction` or an SCG route under a served client prefix fails startup with TL0053, since
the gateway would shadow it or race it. That includes a pattern that can match there, such as `/api/mobile/{id}` or
`/api/**` for a client prefix `/api/mobile/order`, and a host catch-all `/**`. SCG `TokenRelay` sends the gateway's OAuth2-client token instead.
Mutual TLS and network policy remain host choices; Topolith supplies no gateway-signed cross-host identity header.
The sample echoes a demonstration token to prove header pass-through; it does not configure token validation.

## Test both placements

The `@Incubating` `TopolithPlacementTest` in `topolith-spring-test` runs every test in a subclass twice, with one
module `internal` and then `loopback`. Call `super("user")` in the subclass constructor and use
`withPlacement(WebApplicationContextRunner)` to apply the selected mode to a listening servlet test context.
Supply the other modules' explicit modes and close each context through the runner callback. Keep the test outside
the module package. SCG stays optional: add the gateway dependencies to the test host yourself.

Assert status, headers, body and security behaviour in both placements, including filter failures and body limits.
The [gateway sample](samples.md#gateway-host) also runs the same token/table assertions against internal and loopback
placements and checks that a `none` module contributes neither handler nor route.

## Actuator table and diagnostics

Expose the read-only endpoint with `management.endpoints.web.exposure.include=topolith` and read
`GET /actuator/topolith`. Its additive `audiences` object is keyed by audience name. Each entry has its source
`path`; gateway entries also have `modules`, keyed by module id, with `served`, `clientPrefix`, `sourcePrefix`,
`target` and `filters`. Targets are `in-process`, `loopback`, a credential-stripped URL, `lb://<service-id>` or
`not served`. Filters are resolved operation names in execution order, without arguments. Loopback keys are omitted.
Use the reported `sourcePrefix` when consuming the table. With no listed audiences, the object is empty; without the
optional gateway module, source paths remain available. Existing module and refresh fields keep their shape.

The [diagnostic catalog](diagnostics.md) covers TL0049–TL0062: contract/audience mixing (TL0049), declarations
(TL0050), mixed exception advice (TL0051), listing (TL0052), paths (TL0053), reserved source keys (TL0054), stray module
overrides (TL0055), dependencies (TL0056), filter resolution (TL0057), filter support (TL0058), security
dispatchers (TL0059), descriptor agreement (TL0060), missing failure advice (TL0061), and async handlers (TL0062).
