/**
 * Node-safe host half of @mca/dsh-client-composer.
 *
 * The browser half (lib/client.js) is a browser loader envelope and MUST NOT be imported in Node - doing so
 * throws `window is not defined` before any code runs. The cordis loader imports the row's package by name in Node,
 * which follows `main`; so `main` points here instead of at the browser envelope.
 *
 * This module is deliberately inert: the three-way control renders in the browser, not on the host. It exists so the
 * row resolves without throwing, and so exports["./client"] can name the browser entry that the module loader serves.
 */
export const name = 'mca-dsh-client-composer';

/** Host half installs nothing: there is no host-side behaviour for a composer control. */
export function apply() {}
