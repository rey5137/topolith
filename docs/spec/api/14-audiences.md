# 14 — Gateway audiences

This file specifies audience declaration, source routes and gateway routes, filters, placement parity and bypass.
Descriptor, external exposure and actuator amendments are specified in `api/10-descriptors.md`,
`api/12-external.md` and `api/13-validation-actuator.md`; diagnostic meanings are in `reference/90-catalog.md`.

## Rules

### R-AUD-01 — Declaration and classification

`@Audience` in `io.github.rey5137.topolith.contract` is `@Incubating`, retained at runtime and allowed on a handler
method, controller class or controller package's `package-info.java`. Names are lowercase runs of letters, digits and
`-`. A method declaration replaces a class declaration, which replaces a package declaration; `@Audience({})` opts
out. An interface method declaration applies to an implementing handler unless that method declares its own audience.
Startup compares descriptors and validates class-based declarations against all concrete controllers in internal module
packages in the directory or JAR containing the module descriptor, regardless of active profiles, conditions, web
environment or proxies (D-150). Other classpath roots, anonymous classes and local classes are skipped. The unowned
handler bean check, including host controllers, runs only when a `RequestMappingHandlerMapping` exists. Invalid
`@Audience` names fail startup with TL0050 (D-148). A method may name several audiences, and reads the
selected name from `Audience.REQUEST_ATTRIBUTE` (`io.github.rey5137.topolith.contract.Audience.name`).

A controller may mix contract and audience methods. An audience on a contract method, including one inherited from
the class or package, fails with TL0049. `@Audience` on a non-handler method, a class not owned by the module (D-129)
or a package without a handler fails with TL0050. One registry classifies each `HandlerMethod` as contract, audience
(with its audience set), plain module or host route. Context handling, problem translation, the `Topolith-Module`
header, call observation, route marking and D-126/D-129 coverage consult that registry per method. Audience methods
get none of the contract wire's behaviour; R-EXT-07 applies only to contract-method calls.

Spring's type-scoped advice and in-class `@ExceptionHandler`, `@InitBinder` and `@CrossOrigin` apply to both kinds of
method in a mixed class. A mixed class declaring `@ExceptionHandler` raises warning TL0051. An audience's error shape
is its module's own Spring advice, not a Topolith advice type. If Spring's `ExceptionHandlerMethodResolver` finds no
handler for `ModuleUnavailableException` on an audience controller or an applicable `ControllerAdviceBean`, startup
logs warning TL0061 naming the audience and handler; a host resolver may still handle it. Implements D-138 and D-144.

An AOT build checks internal module classes against the descriptor before generating the snapshot (D-186), including
inactive handlers and declarations without active beans. AOT runtime does not repeat that class scan; ownership,
classification and handler warnings, including TL0061, still run against the runtime handler beans.

- AC-AUD-01 (M9.2): Method, class and package declarations obey replacement precedence, empty opt-out, valid names,
  runtime retention and multiple audiences; an invalid annotation name fails startup with TL0050.
- AC-AUD-02 (M9.3): A contract method with a direct or inherited audience fails with TL0049; an explicit empty
  declaration opts it out.
- AC-AUD-03 (M9.2): A non-handler method, unowned class or handler-free package carrying `@Audience` fails with
  TL0050.
- AC-AUD-04 (M9.3): A mixed controller keeps contract context, problem translation, header, observation, route marking
  and coverage on its contract method; its audience method receives none of the contract wire behaviour, including
  for `Topolith-Tenant`, `Topolith-Mdc-*` and `Topolith-Context-*` headers and an unauthenticated bearer.
- AC-AUD-05 (M9.3): A mixed class declaring `@ExceptionHandler` logs TL0051. Startup logs TL0061 naming the audience
  and handler when neither the controller nor any applicable `ControllerAdviceBean` handles
  `ModuleUnavailableException`, and does not log it when either does.
- AC-AUD-06 (M9.4): A shared method is mapped for each listed audience and receives its selected name in
  `Audience.REQUEST_ATTRIBUTE`; package declarations work in AOT with a `package-info` reflection hint.
- AC-AUD-24 (M9.2): The processor records audience names in the optional descriptor list, omits it when empty, and an
  internal module whose descriptor disagrees with its classes fails with TL0060.

### R-AUD-02 — Audience routes in a host

An audience is listed when the host has a `topolith.audiences.<a>` entry (D-149). Its name follows R-AUD-01; an
invalid key name fails startup with TL0052 (D-148). `topolith.audiences.<a>.path` is its required source prefix; a
missing, blank or non-`/`-prefixed path fails startup with TL0053 (D-149). Paths use literal segments: each is a
non-empty RFC 3986 `pchar` run without `%` or `;` and not `.` or `..`, so `//`, whitespace, `#`, non-ASCII, `*`, `?`,
`{` and `}` fail with TL0053; trailing slashes are tolerated and ignored (D-167). Gateway client prefixes follow the
same rule. These keys are `@Incubating`, fixed at
refresh and at build time for AOT. An internal or loopback module maps each audience method once per listed
audience as `<audience path>/<module id><handler path>`, regardless of exposure. Audience routes are Spring MVC
only: a reactive host that lists an audience an internal or loopback module declares fails with TL0028 (D-167); a
reactive host listing nothing, or only audiences of `none` or `external` modules, starts. The module id segment is forced;
`topolith.audiences.<a>.modules.<id>.path` is reserved and fails with TL0054 if set. Uniqueness checks use resolved
source prefixes. A `none` or `external` module maps no audience route.

The D-44 post-processor unregisters the detected audience mapping and registers one per listed audience using
`RequestMappingInfo.mutate().paths(...)`, retaining custom conditions, CORS and API version strategy. A remapping clash
fails with TL0048. Contract methods retain R-EXT-05 behaviour. No `WebMvcRegistrations` bean or
`getMappingForMethod` override is used. A listed audience that no topology descriptor declares fails with TL0052;
same or nested audience paths, or a path overlapping a module's `/<id>` contract prefix, fail with TL0053. A public
`AudienceRequestMatcher` bean per listed audience permits the host security chain to protect the plain Spring MVC
routes; Spring advice and server observation apply. Implements INV-2, INV-4, INV-9 and D-139.

- AC-AUD-07 (M9.4): Internal and loopback audience routes use the resolved prefix even for unexposed modules;
  remapping retains conditions, CORS and version strategy, and contract mappings retain their exposure behaviour.
- AC-AUD-08 (M9.4): Neither a `none` nor an `external` module contributes an audience route (INV-2).
- AC-AUD-09 (M9.4): An invalid audience key name or an undeclared listed audience fails startup with TL0052; a
  missing, blank, non-`/`-prefixed or pattern-containing path, equal or nested audience paths and a contract prefix
  overlap fail with TL0053; a reserved source-path key fails with TL0054 and a remapping clash with TL0048.
- AC-AUD-10 (M9.4): Each listed audience has an `AudienceRequestMatcher` usable by a security chain, and its routes
  use Spring MVC advice and server observation.
- AC-AUD-26 (M9.4): A host listing no audiences retains its pre-audience behaviour, including D-44 unmapping.

### R-AUD-03 — Gateway routes and targets

A host enables a gateway independently per audience with `topolith.audiences.<a>.gateway.enabled`. For every topology
module whose descriptor declares that audience, it registers one `RouterFunction` at `<client prefix>/**`, replacing
the client prefix with the resolved source prefix. `gateway.path` defaults to the audience path;
`gateway.modules.<id>.path` defaults to `<gateway path>/<id>`. The target is in-process for `internal`, this host over
HTTP with R-EXT-10 faults for `loopback`, and the module's fixed URL or LoadBalancer service-id endpoint with
R-EXT-03 timeouts for `external`. A `none` module has no route and is logged and listed by the actuator as not served.
Topolith builds the target handlers; it does not use SCG's `http()` or `forward()` targets. Contract client retries and
breakers do not apply unless gateway filters add SCG `Retry` or `CircuitBreaker`. An HTTP target follows no redirects;
its transport failure is answered 504 after a timeout, 502 otherwise and 503 without a service instance (D-152).
An `external` route sends to `<remote.url><audience path>/<id>/...`, so the provider host must list the same audience at
the same path as the gateway host (a differing path is a 404 at the provider, not a startup failure) and needs no gateway
or loopback key of its own.

A blank, non-`/`-prefixed or pattern-containing `gateway.path` or `gateway.modules.<id>.path` fails with TL0053.
Served client prefixes must not overlap each other, a source prefix this host maps or a `/<id>` contract prefix
(TL0053, D-151); a host `@RequestMapping`, another `RouterFunction` or an SCG `Path` route under a served client
prefix, which the gateway would shadow or race, fails likewise (TL0053, D-168). Each gateway audience with a served module also gets an
`AudienceRequestMatcher` bean `topolithAudienceGatewayRequestMatcher.<a>` matching all its served client prefixes
(D-169). Keys of a gateway that is not enabled are not read; an invalid `gateway.enabled` fails with TL0052
(D-153).
`gateway.modules.<id>.*` for a `none`, unknown or non-declaring module fails with TL0055. Enabling a gateway without
SCG Server MVC, `topolith-spring-cloud-gateway` or Boot's HTTP client support fails with TL0056 naming the
dependency, as does a non-web host (naming Spring MVC) or SCG Server MVC switched off by
`spring.cloud.gateway.server.webmvc.enabled=false`; a reactive gateway host fails with TL0028 instead, whatever its
classpath (D-154). Each audience's routes, prefixes, filters and security chains are separate; server port,
forwarded-header strategy, SCG Server MVC settings and rate-limiter backing store are process-wide. Per-audience ports
are out of scope. Implements INV-3, INV-4, INV-7, D-140, D-151 to D-154, D-168 and D-169.

- AC-AUD-11 (M9.5): Internal, loopback and external routes use their specified targets, prefix rewriting, endpoint,
  timeouts and loopback faults; `none` is logged and reported as not served and contributes no gateway route (INV-2).
  The internal target is tested with M9.7, which builds it.
- AC-AUD-12 (M9.5): Invalid gateway paths and client prefixes overlapping each other, a source path or a contract
  prefix fail with TL0053; configuration for a `none`, unknown or non-declaring module fails with TL0055.
- AC-AUD-13 (M9.5): A missing SCG Server MVC, gateway module or Boot HTTP client dependency, tested separately, fails
  with TL0056 naming it, as do a non-web host (naming Spring MVC) and SCG Server MVC switched off; a reactive gateway
  host fails with TL0028, also without SCG Server MVC (D-154). Gateway HTTP targets do not inherit contract retry or
  breaker settings.
- AC-AUD-14 (M9.8): Two gateways in one host keep routes, client prefixes, filters and security chains separate while
  sharing the process-wide port, forwarded-header and SCG settings and rate-limiter store.
- AC-AUD-29 (M9 gate): A host `@RequestMapping`, another `RouterFunction` bean or an SCG `Path` route under a served client
  prefix fails with TL0053 naming both; a host route outside every prefix and the audience source mappings stay green.
- AC-AUD-30 (M9 gate): Each gateway audience with a served module has `topolithAudienceGatewayRequestMatcher.<a>`
  matching every served client prefix, including module path overrides and under a non-root servlet path (the source
  matcher too); there is none when the gateway is disabled or every declaring module is `none` (INV-2).
- AC-AUD-25 (M9.9): The actuator reports each audience's source path and gateway module client prefix, resolved source
  prefix, target and resolved filters, including a `none` module as not served.

### R-AUD-04 — Filters

Gateway filters are Spring `HandlerFilterFunction<ServerResponse, ServerResponse>` instances resolved from SCG Server
MVC shortcut names, including adopter filters supplied through `SimpleFilterSupplier`. The `@Incubating` keys
`topolith.audiences.<a>.gateway.filters` and `topolith.audiences.<a>.gateway.modules.<id>.filters` are lists;
they run in list order: the audience list, then the module list. An unresolved name fails with TL0057, and the
audience list is resolved once per `none` module as well, so a typo fails in every topology (D-167). Resolution
uses SCG's public `FilterDiscoverer`, `FilterProperties` and operation invokers, with its private binding
reimplemented and pinned by a test. Body filters take functions and are exposed through an adopter's named filter.
Matching operations from an adopter that collide with another matching operation fail with TL0057 (D-155).
Adopter multi-argument shortcuts must be compiled with `-parameters` for SCG binding.
Implements INV-1, INV-4 and D-141.

- AC-AUD-15 (M9.6): Built-in and adopter shortcut filters resolve and run in audience-then-module order, including a
  named wrapper for a body filter, from the two configured lists; their request rejection, rewrite and response
  decoration are retained.
- AC-AUD-16 (M9.6): An unresolved filter fails with TL0057; a binding test pins shortcut parsing and invocation to
  the supported SCG version.

### R-AUD-05 — Placement parity

Filters see HTTP `ServerRequest` and `ServerResponse` in every placement. Every internal target dispatches a servlet
request wrapper built from the final request's method, URI, query, headers and body, the headers passed through
SCG's request header filters as for an HTTP target, and buffers the response for response-side filters. It reads
the body from the servlet request, forwards into a buffering response over a stub, publishes the buffered body as
SCG's client-response stream attribute and returns `GatewayServerResponse` with mutable response headers. No filter
silently stops working in one placement: a built-in filter that picks the URL the request is sent to (`Uri`,
`RequestHeaderToRequestUri`) fails with TL0058 on every Topolith gateway route, in any placement (D-159, D-166).

Bodies buffered by filters, including chunked bodies, are limited by the audience's `gateway.max-body-size`
(default 256 KiB) in every placement: an oversized request returns 413 and an oversized response 502 before the
filter sees it. A request body no filter buffers streams to the target in every placement. A response no filter
buffers streams from a loopback or external target; an internal target holds the target's whole response in memory
outside that limit, so it answers the same status, headers and body as over HTTP (D-156). The internal target's
parameters are those the HTTP target hop sees: the query only while SCG's form filter is present, otherwise the query
and the urlencoded fields of a `POST` body up to `server.tomcat.max-http-form-post-size` (oversized: 413); a
multipart request to an internal target answers 415 (D-158). A target that sends an error or fails before committing
gets an `ERROR` dispatch to the host's last registered global error page (Boot's `spring.web.error.path` with the
dispatcher servlet path included). Without a global page or if dispatch fails, the captured status stands.
An audience handler returning an asynchronous result on an internal gateway route fails
with TL0062; at runtime an internal target that starts asynchronous processing answers 502 (D-157). The audience
security chain runs once on the internal forward as on the HTTP target hop; excluding `FORWARD` from
`spring.security.filter.dispatcher-types` with an internal gateway target fails with TL0059. The internal target
records one `http.server.requests` observation for the target hop, matching the gateway and target observations over
HTTP. `topolith-spring-test` supplies a helper running one test class with a module `internal` and `loopback`.
Implements D-142 and D-156 to D-159.

With the JDK HTTP client, `SetRequestHostHeader` and preservation of a custom `Host` are known placement
differences: an internal forward retains the header, while the JDK client derives the HTTP hop's `Host` from its
target URI. D-162 records this exception and AC-AUD-20 pins the distinct outputs; other filter-family comparisons
remain equal. The servlet two-placement helper is R-TEST-05 / D-161.

- AC-AUD-31 (M20.1): Internal and loopback targets answer with the same error status, content type and body with a
  custom error path, servlet path or context path. The original status stands when the page cannot answer.
  If the target throws before committing, both placements discard the partial body and answer 500 when no page
  is registered or only a page for another status is registered. Without a global page or its dispatcher, or if
  the page fails before committing, the internal target returns an empty body without Content-Type or
  Content-Length, omitting Tomcat's error report. It keeps the target's other headers, including WWW-Authenticate
  on a 401, as loopback does. It drops headers the failed page added, which Tomcat keeps on loopback (D-158).
  After `sendError(401)`, flushing the response buffer, writer or output stream still yields the same JSON error
  page and Content-Type in both placements, without any buffered writer text.
  Covered by `InternalTargetTest.ac_aud_31_*` and `TargetRequestTest.ac_aud_31_*`.
- AC-AUD-17 (M9.7): The internal target preserves final request method, URI, query, headers (through SCG's request
  header filters, as over HTTP) and body, and response body and headers through request and response filters and
  records exactly one `http.server.requests` observation for the target hop; a target failure or error gets the error
  page with the same status and body as over HTTP, and without an error page the same status; an unsupported
  built-in filter that picks the target URL fails with TL0058 (D-166).
- AC-AUD-18 (M9.7): Request and response bodies buffered by filters, including chunked bodies, respect the default and
  configured limits and return 413 and 502 respectively, with internal and loopback targets; without a body filter, a
  request and a response larger than the limit pass unchanged in both, and the internal target reads no request byte
  before the dispatch.
- AC-AUD-19 (M9.7): Excluding `FORWARD` with an internal gateway target fails with TL0059.
- AC-AUD-20 (M9.8): Each built-in filter family has the same observable behaviour with internal and loopback targets,
  using the two-placement test helper. The JDK client custom `Host` difference is pinned explicitly (D-162). An external
  target, a provider host running the module internal, matches internal for the request-header, response-header, path,
  request-body, response-body and status families and for provider 404 and 503 answers; its `Host` is the provider's
  authority (D-162). The other families are compared internal and loopback only.
- AC-AUD-21 (M9.8): Security decisions and gateway and target server observations match across internal and loopback
  placements, and across an external provider host, with one security decision on each target hop. The external
  target hop is a plain `REQUEST` at the provider, where internal is a `FORWARD`. A shared once-per-request security filter runs on the
  internal `FORWARD` even while its gateway invocation is active; the gateway's marker is restored afterward (D-163).
- AC-AUD-27 (M9.7): An internal gateway route to an async-returning audience handler fails startup with TL0062; a
  non-gatewayed or loopback module with the same handler does not.
- AC-AUD-28 (M9.7): Urlencoded form fields, rewritten by filters or not, reach the handler the same with internal and
  loopback targets, with and without SCG's form filter; a multipart request to an internal target answers 415.

### R-AUD-06 — Bypass and trust

A gateway host answers 404 to direct `REQUEST` dispatches on the source paths of its gatewayed audiences. Its own
in-process target may reach them. Its loopback hop carries a random per-start key; the gateway strips that header from
every client request and permits its own keyed hop. The key never leaves the process. A host serving an audience
without gatewaying it accepts direct requests. For proxied hosts, the recommended setup passes through the client's
`Authorization` and validates the token as an OAuth2 resource server at each host's `AudienceRequestMatcher`.
SCG `TokenRelay` instead sends the gateway's OAuth2-client token. Mutual TLS or network policy is an adopter choice;
Topolith supplies no gateway-signed cross-host header. Gateway routes, internal dispatch and this gate resolve paths
within the dispatcher servlet path (`spring.mvc.servlet.path`), so source patterns match with it removed (D-165).
Implements INV-8, D-145, D-160 and D-165.

- AC-AUD-22 (M9.8): Direct requests to gatewayed source paths return 404, internal and keyed loopback hops succeed,
  client-supplied key headers are stripped, and a fresh key is generated per start. With
  `spring.mvc.servlet.path=/api` a client request under the gateway path answers the same in both placements and a
  direct request to the source path under `/api` answers 404.
- AC-AUD-23 (M9.8): A non-gateway serving host accepts direct audience requests; the gateway passes the client's
  authorization through for validation by the proxied host.

Descriptor audience names and startup agreement are governed by R-DESC-02; the actuator route table is governed by
R-VAL-05. Servlet gateway scope and exclusions are in R-ROAD-01 and RFC 0003 §9 (D-146).
