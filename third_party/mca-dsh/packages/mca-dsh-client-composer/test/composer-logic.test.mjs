/**
 * Tests for the @mca/dsh-client-composer logic.
 *
 * These assert the RESOLUTION LOGIC, which is the part that can be wrong independently of the UI: which mode maps to
 * which official call, and that a missing service degrades instead of throwing. The UI itself is a segmented control;
 * asserting its DOM would test react, not our behaviour.
 */
import assert from 'node:assert/strict';
import test from 'node:test';

import {
  MODES, SURFACE, FIELD, NAMESPACE, DEFAULT_MODE,
  modeOf, planFor, applyPlan,
} from '../src/logic.mjs';

test('there are exactly three modes, and the third is the one the official UI lacks', () => {
  assert.equal(MODES.length, 3);
  const ids = MODES.map((m) => m.id);
  assert.deepEqual(ids, ['queue', 'steer', 'interrupt']);
  // queue and steer are the official busyEnter values (section 119); interrupt is ours.
  assert.deepEqual(ids.filter((id) => id !== 'interrupt'), ['queue', 'steer']);
});

test('the surface is the measured list child of the official composer', () => {
  // dsh-client-ui-conversation declares it as { kind: "list", scope: "session" } - verified in section 120.
  assert.equal(SURFACE, 'conversation.input.right');
});

test('settings live in our own namespace, not the official one', () => {
  // Writing into the official "ui-conversation" namespace would collide with busyEnter's own schema.
  assert.ok(NAMESPACE !== 'ui-conversation');
  assert.equal(FIELD, 'mcaSubmitMode');
});

test('modeOf falls back for unknown or missing values', () => {
  assert.equal(modeOf('queue'), 'queue');
  assert.equal(modeOf('steer'), 'steer');
  assert.equal(modeOf('interrupt'), 'interrupt');
  assert.equal(modeOf('nonsense'), DEFAULT_MODE);
  assert.equal(modeOf(undefined), DEFAULT_MODE);
  assert.equal(modeOf(null), DEFAULT_MODE);
  assert.equal(modeOf(''), DEFAULT_MODE);
});

test('interrupt stops only when a turn is running, then submits', () => {
  // The stop call is pointless on an idle composer, so it must be conditional.
  assert.deepEqual(planFor('interrupt', true), { stop: true, submit: 'queue' });
  assert.deepEqual(planFor('interrupt', false), { stop: false, submit: 'queue' });
});

test('queue never stops and submits as queue', () => {
  assert.deepEqual(planFor('queue', true), { stop: false, submit: 'queue' });
  assert.deepEqual(planFor('queue', false), { stop: false, submit: 'queue' });
});

test('steer never stops and submits as steer', () => {
  assert.deepEqual(planFor('steer', true), { stop: false, submit: 'steer' });
  assert.deepEqual(planFor('steer', false), { stop: false, submit: 'steer' });
});

test('applyPlan calls the official stop then the official submit', () => {
  const calls = [];
  const keyboard = {
    stop: () => calls.push('stop'),
    submit: (mode, gesture) => calls.push('submit:' + mode + ':' + gesture),
  };
  const ok = applyPlan({ stop: true, submit: 'queue' }, keyboard);
  assert.equal(ok, true);
  assert.deepEqual(calls, ['stop', 'submit:queue:enter']);
});

test('applyPlan stops nothing when the plan says so', () => {
  const calls = [];
  const keyboard = {
    stop: () => calls.push('stop'),
    submit: (mode, gesture) => calls.push('submit:' + mode + ':' + gesture),
  };
  applyPlan({ stop: false, submit: 'steer' }, keyboard);
  assert.deepEqual(calls, ['submit:steer:enter']);
});

test('a missing keyboard degrades to a no-op instead of throwing', () => {
  // A contribution must never break the composer it is mounted into.
  assert.equal(applyPlan({ stop: true, submit: 'queue' }, undefined), false);
  assert.equal(applyPlan({ stop: true, submit: 'queue' }, null), false);
});

test('a keyboard without stop refuses the interrupt gesture rather than sending anyway', () => {
  // Silently downgrading "interrupt and send" to "send" would surprise the user, so it must decline.
  const keyboard = { submit: () => {} };
  assert.equal(applyPlan({ stop: true, submit: 'queue' }, keyboard), false);
});

test('a keyboard without submit refuses every gesture', () => {
  const keyboard = { stop: () => {} };
  assert.equal(applyPlan({ stop: false, submit: 'queue' }, keyboard), false);
});
