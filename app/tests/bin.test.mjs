// The apps' BinTest, case for case: node app/tests/bin.test.mjs
import assert from 'node:assert/strict';
import { expired, left } from '../js/bin-rules.js';

const DAY = 24 * 60 * 60 * 1000, NOW = 1_800_000_000_000;
assert.equal(expired(NOW - 29 * DAY, 30, NOW), false);
assert.equal(expired(NOW - 30 * DAY, 30, NOW), true);
assert.equal(expired(NOW - 30 * DAY, 90, NOW), false);
assert.equal(expired(NOW, 0, NOW), true);
assert.equal(expired(0, 0, NOW), false);
assert.equal(left(NOW, 30, NOW), 30);
assert.equal(left(NOW - 1, 30, NOW), 30);
assert.equal(left(NOW - 29 * DAY, 30, NOW), 1);
assert.equal(left(NOW - 40 * DAY, 30, NOW), 1);
console.log('bin: ok');
