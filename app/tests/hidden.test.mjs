// The apps' HiddenNotesTest, case for case: node app/tests/hidden.test.mjs
import assert from 'node:assert/strict';
import { resolveHidden } from '../js/hidden-rules.js';

// An edit made before hearing it was hidden elsewhere never brings it back.
assert.equal(resolveHidden(false, true, null, false), true);
// Shown again elsewhere: shown here too.
assert.equal(resolveHidden(true, false, null, false), false);
// Chosen here and not sent yet: that's the later word.
assert.equal(resolveHidden(false, true, false, false), false);
assert.equal(resolveHidden(true, false, true, false), true);
// The catch-up: hidden on either side is hidden, unless something was chosen here.
assert.equal(resolveHidden(false, true, null, true), true);
assert.equal(resolveHidden(true, false, null, true), true);
assert.equal(resolveHidden(false, false, null, true), false);
assert.equal(resolveHidden(true, true, false, true), false);
console.log('hidden: ok');
