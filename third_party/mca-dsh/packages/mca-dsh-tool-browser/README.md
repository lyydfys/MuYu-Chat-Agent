# @mca/dsh-tool-browser

The ten browser tools the model can call, served through MCA's App-local capability bridge.

This is the only family whose transport is **one route with a POST envelope**: `POST /browser` carrying
`{ op, ...args }`, where `op` is one of the wire values the App's own `DshBrowserCall` enum defines. The other MCA tool
families use one GET route per tool, and the shared client branches on `TRANSPORT.envelope` rather than forking.

## Where the contract came from

There is no `third_party` copy of this package and no npm publication, so its contract was learned by **running the copy
inside `payload.zip`**: the reference `apply()` was executed with a recording `ctx.tools`, and the ten tool ids, parameters
and output schemas are what `defineTool` received. The operation names and timeouts come from our own
`DshBrowserCall.kt`, which documents itself as "the 13 wire operations behind the 10 official browser_* tools".

Nothing from the reference implementation is copied: the client here is independently written against the measured
interface.

## Operation models

Three shapes exist, and the client dispatches on them:

| model | meaning | tools |
| --- | --- | --- |
| `single` | one wire value, no choice | caps, open, snapshot, find, click, type, read, scroll |
| `expands` | caller's `op` selects among distinct wire values | `browser_tabs` -> `tabs.list/new/switch/close` |
| `subOp` | wire is fixed; a sub-operation travels as an argument | `browser_nav` -> `nav` + back/forward/reload/close/down/up/top/bottom |

Treating `tabs` and `nav` alike would send `op: "list"` (not a wire value) or `op: "back"` (not an operation), and our
own server would reject both.

## Result discipline

`output.schema` is `additionalProperties: false`, so results are assembled field by field from an allow list derived from
each tool's declared schema - never spread from the server body.

## Failure behaviour

A tool never throws. A missing token, an unreachable server, a timeout, a non-200 status, a non-JSON body and a capability
rejection all become `{ ok: false, error }`.
