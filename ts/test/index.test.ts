import assert from 'node:assert/strict';
import test from 'node:test';
import {
  type ProctorEvent,
  AUTO_SUBMIT_SWITCH_THRESHOLD,
  dedupeBurst,
  deviceFingerprint,
  deviceFingerprintWith,
  cryptoSubtleFingerprint,
  isAbnormalZoom,
  overallSeverity,
  shouldAutoSubmit,
  zoomSeverity,
} from '../src/index.js';

function ev(eventType: ProctorEvent['eventType'], ts: number, severity: ProctorEvent['severity'] = 'MID'): ProctorEvent {
  return { eventType, ts, severity, detail: {} };
}

test('缩放判定：1.0 正常，偏离超阈值判异常', () => {
  assert.equal(isAbnormalZoom(1), false);
  assert.equal(isAbnormalZoom(1.05), false);
  assert.equal(isAbnormalZoom(1.3), true);
  assert.equal(isAbnormalZoom(0.5), true);
  assert.equal(isAbnormalZoom(Number.NaN), false);
});

test('缩放严重度：轻微 MID，严重 HIGH', () => {
  assert.equal(zoomSeverity(1.2), 'MID');
  assert.equal(zoomSeverity(1.8), 'HIGH');
});

test('设备指纹确定性且为 64 位十六进制', () => {
  const a = deviceFingerprint('ua|1920x1080|Asia/Shanghai');
  const b = deviceFingerprint('ua|1920x1080|Asia/Shanghai');
  const c = deviceFingerprint('different|features');
  assert.equal(a, b);
  assert.notEqual(a, c);
  assert.match(a, /^[0-9a-f]{64}$/);
});

test('切屏达阈值才触发自动处置建议', () => {
  const two = [ev('BLUR', 1), ev('VISIBILITY', 2)];
  const three = [...two, ev('FULLSCREEN_EXIT', 3)];
  assert.equal(shouldAutoSubmit(two), false);
  assert.equal(shouldAutoSubmit(three), true);
  assert.equal(AUTO_SUBMIT_SWITCH_THRESHOLD, 3);
});

test('批量事件去抖：同类型 1 秒内合并', () => {
  const events = [ev('BLUR', 1000), ev('BLUR', 1500), ev('BLUR', 3000), ev('ZOOM', 3100)];
  const out = dedupeBurst(events, 1000);
  assert.equal(out.length, 3);
  assert.deepEqual(out.map((e) => e.ts), [1000, 3000, 3100]);
});

test('整体严重度：任一 HIGH 即 HIGH', () => {
  assert.equal(overallSeverity([ev('BLUR', 1, 'MID')]), 'MID');
  assert.equal(overallSeverity([ev('BLUR', 1, 'MID'), ev('ZOOM', 2, 'HIGH')]), 'HIGH');
  assert.equal(overallSeverity([]), 'LOW');
});

test('可插拔 hash：注入的摘要函数被调用', async () => {
  let seen = '';
  const out = await deviceFingerprintWith('ua|feature', (s) => { seen = s; return 'abc123'; });
  assert.equal(seen, 'ua|feature');
  assert.equal(out, 'abc123');
});

test('crypto.subtle 摘要：Node 20+ 返回 64 位十六进制', async () => {
  const out = await cryptoSubtleFingerprint('ua|feature');
  assert.match(out, /^[0-9a-f]{64}$/);
  assert.notEqual(out, await cryptoSubtleFingerprint('other'));
});
