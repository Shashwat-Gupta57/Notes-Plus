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
// The apps' HiddenLockTest.theNewestLockWins, case for case.
import { settleLock, chosenAt } from '../js/hidden-rules.js';
for (const [want, ...args] of [[1, true, true, 0, 500], [1, true, true, 400, 500], [-1, true, true, 600, 500], [1, true, true, 1, 500],
  [1, true, true, 1, 1], [-1, true, false, 500, 0], [0, true, false, 0, 0], [1, false, true, 900, 500], [0, false, false, 900, 0]]) {
  assert.equal(settleLock(...args), want, args.join());
}
assert.equal(chosenAt(500, 400), 500);
assert.equal(chosenAt(500, 900), 901);
console.log('hidden: ok');
