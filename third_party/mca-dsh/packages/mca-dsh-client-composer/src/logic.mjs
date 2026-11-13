/**
 * Pure logic for @mca/dsh-client-composer - no JSX, no react import, so it is testable standalone.
 *
 * The rendering half lives in component.mjs and imports react/jsx-runtime, which only exists at runtime from the host
 * seed table (payload's `staticModules`). Keeping the two apart means the decision logic is verifiable in a plain Node
 * process, which is the same separation the other MCA packages already use.
 *
 * Measured basis (§119, §120):
 *   * official busyEnter is ["queue","steer"] only; there is no stop-then-send
 *   * the stop control and the submit action are both publicly reachable
 *   * `conversation.input.right` is a { kind: "list", scope: "session" } child of the official composer
 */

const MODES = [
  { id: 'queue', label: '排队发送', title: '当前轮次结束后发送' },
  { id: 'steer', label: '插话发送', title: '把消息插进正在运行的轮次' },
  { id: 'interrupt', label: '中断并发送', title: '停止当前轮次，然后立即发送' },
];

const SURFACE = 'conversation.input.right';
const FIELD = 'mcaSubmitMode';
const NAMESPACE = 'ui-composer';
const DEFAULT_MODE = 'queue';

function modeOf(value) {
  return MODES.some((m) => m.id === value) ? value : DEFAULT_MODE;
}

/**
 * @param mode    chosen mode
 * @param running whether a turn is running
 * @returns {{ stop: boolean, submit: string }}
 */
function planFor(mode, running) {
  const id = modeOf(mode);
  if (id === 'interrupt') return { stop: running === true, submit: 'queue' };
  if (id === 'steer') return { stop: false, submit: 'steer' };
  return { stop: false, submit: 'queue' };
}

/**
 * Dispatch through the official keyboard service.
 *
 * Declines rather than degrades when a needed action is missing: silently turning "interrupt and send" into "send"
 * would surprise the user, and a contribution must never throw inside the composer it is mounted into.
 */
function applyPlan(plan, keyboard) {
  if (keyboard === undefined || keyboard === null) return false;
  if (plan.stop) {
    if (typeof keyboard.stop !== 'function') return false;
    keyboard.stop();
  }
  if (typeof keyboard.submit !== 'function') return false;
  keyboard.submit(plan.submit, 'enter');
  return true;
}

export { MODES, SURFACE, FIELD, NAMESPACE, DEFAULT_MODE, modeOf, planFor, applyPlan };
