# @mca/dsh-tool-a11y

The twelve accessibility tools the model can call, served through MCA's own App-local capability bridge.

This package exists so that MCA has **one** Android capability path. The reference implementation mixed two: accessibility
tools over its own loopback port, and everything else through `app_process`/`rish` shell calls. Here there is a single
transport - typed loopback routes guarded by the per-process local token - and no shell.

## What must not change

The model-facing contract is fixed and is proved by test:

| aspect | source of truth |
| --- | --- |
| tool ids, parameter names and types, output schemas | `schema-fixture.json`, measured from the reference byte for byte |
| descriptions | `src/descriptions.json`, verbatim - this text is the model's tool-selection signal |
| routes | `src/endpoints.json`, measured from the reference's own requests |

`lib/contract-tools.js` is **generated** from those fixtures by `build.mjs`. Do not edit it: edit the fixture and
regenerate, or `test/contract.test.mjs` will fail - which is the point, because a silently changed parameter or a dropped
result field would break calls the model has already learned.

## Layout

```
build.mjs              generates lib/contract-tools.js, copies src/transport.mjs -> lib/transport.js
lib/index.js           registration: iterates the generated contract, adds argument validation
lib/transport.js       the bridge client: one bounded GET, typed failures, never throws
lib/contract-tools.js  GENERATED: the twelve tool definitions
schema-fixture.json    measured output schemas (inline, shared:touchOutput, shared:swipeOutput, factory)
src/*.json             measured parameters, descriptions, endpoints
test/                  contract parity (8) and behaviour (13)
```

## Result discipline

`output.schema` is `additionalProperties: false`, and the App's wire vocabulary is 55 fields while any single tool declares
a handful. Results are therefore assembled field by field from an allow list derived from each tool's own declared schema -
never spread from the server body, which would make results invalid as soon as the server emitted one extra diagnostic
field.

## Failure behaviour

A tool never throws. A missing token, an unreachable server, a timeout, a non-200 status, a non-JSON body and a capability
rejection all become `{ ok: false, error }` with a reason the model can act on. One unavailable capability must not abort a
turn.

## Environment

| variable | meaning |
| --- | --- |
| `APP_A11Y_PORT` | port of the App's accessibility capability server (default 3181) |
| `APP_LOCAL_TOKEN` | per-process token the server authorises on; absent means no call can succeed |

## Known gaps

- `android_see` and `android_vscreen_see` appear as names in the reference source but are **never registered**. They are
  deliberately absent here: exposing them would add tools the model never had.
- `android_swipe` and the three touch tools share one output schema (`touchOutput`); `android_swipe` uses `swipeOutput`.
  Changing a shared schema changes several tools at once.
