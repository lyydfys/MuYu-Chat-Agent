# _shared - tool package generator and runtime templates

This directory is **not an installable package** and deliberately has no `package.json` and no `pins.json`.

It holds:

- `generate.mjs` - emits `lib/contract-tools.js` for each family package and copies the runtime in, resolving every
  `__PLACEHOLDER__`. It fails rather than shipping an unresolved token.
- `runtime/` - the transport, registration and two test suites that are copied verbatim into each package.

## Why no pin lock here

A `pins.json` names an installable package; nothing installs this directory, so a lock would require an invented
manifest. Coverage instead comes from the copies: each package's `coreFiles` includes its `lib/index.js` and
`lib/transport.js`, which are byte-for-byte the shared sources. A shared change, once regenerated, breaks three
hash checks at once - the alarm this needs. `generate.mjs` is build-time only; editing it without regenerating
changes nothing that ships.
