/**
 * Node-safe host half of @mca/dsh-client-slot.
 *
 * Same reason as the composer package: the browser half is a browser loader envelope, which cannot be imported
 * in Node. `main` points here so the cordis row resolves cleanly, and exports["./client"] names the served bundle.
 *
 * The slot host behaviour belongs to @mca/dsh-host-slot; this half stays inert.
 */
export const name = 'mca-dsh-client-slot';

export function apply() {}
