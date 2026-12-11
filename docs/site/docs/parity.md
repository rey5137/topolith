# Semantic parity

Topolith does not hide the network. It makes in-process calls follow the rules a network call already has:
arguments and results are values, a call never joins the caller's transaction, and failures are declared. A contract
that holds in `internal` mode then holds in `external` mode too, and changing a mode is a configuration change rather
than a trap.

This is the opposite of classic location transparency (remote EJB, RMI), which made remote calls look local and
broke when the network showed through. The modes are not identical: an external call is slower and can fail in
transit. Those differences are part of every contract instead of being hidden, through mandatory timeouts and
`ModuleUnavailableException`, and the [parity tools](#parity-tools) let you exercise them before production.

Code that only works in-process is a bug even when every internal-mode test passes.

## What holds

| Concern | Rule | How it is enforced |
|---|---|---|
| Transactions | A contract call is never part of the caller's transaction. An internal call suspends the caller's transaction (`NOT_SUPPORTED`); the callee's own `@Transactional` decides whether to start one. | A boundary proxy. The counter `topolith.contract.calls.in.transaction` (tags `module`, `contract`) counts calls made inside an active transaction. |
| Contract types | No `Page`, `Stream`, entities, `InputStream` or lazy proxies in a contract signature or a published event's fields. | ArchUnit rule from the module's API packages (see [Boundaries](boundaries.md)). |
| Errors | Declared exceptions keep their type across HTTP; transport failures become `ModuleUnavailableException`. | The provider's problem resolver and the caller's client advice (see [External mode](external-mode.md)). |
| Timeouts | Every external client has connect and read timeouts. | Defaults of 2s and 5s. |

```mermaid
flowchart LR
    A["Caller in a transaction"] --> B{"payment mode"}
    B -->|internal| C["Boundary suspends the transaction<br/>callee decides its own"]
    B -->|external| D["HTTP call<br/>never shares the transaction"]
    C --> E["Same observable behaviour"]
    D --> E
```

A `final` handler class (`@Controller`, `@RestController` or `@RequestMapping`) that implements a contract of an
internal module cannot be proxied by class, so startup fails with `TL0029`, whether or not the host has a transaction
manager or an `ObservationRegistry` bean. Make the class non-final.

## In-process-only traps

Avoid anything that works only when caller and callee share a JVM:

- a shared transaction across a contract call;
- a mutable argument or result the callee changes for the caller to see;
- `Page`, `Stream`, an entity or a lazy proxy in a contract;
- a `ThreadLocal` context that the callee reads.

Arguments and results must be values.

## Parity tools

[Loopback mode](modes.md) calls an in-process module over HTTP. [Testing](testing.md) covers the by-value proxy and mode matrix; [Modes](modes.md) describes fault injection. [External mode](external-mode.md) explains outgoing authentication, context
propagation and call observations across modes.
