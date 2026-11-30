/**
 * The apps' HiddenNotes.resolve: whether a note is hidden, given this browser's copy, the account's, and
 * what was chosen here since (null: nothing). `catchUp`: the copy may come from a version that didn't
 * know of hiding, so hidden on either side is hidden.
 */
export function resolveHidden(local, remote, pending, catchUp) {
  if (pending !== null) return pending;
  return catchUp ? local || remote : remote;
}

/**
 * What to do about the account's lock on hidden notes (`there`: its time, with one `online`) and the one
 * here (`here`: 0 for none; `mine`: not another account's): 1 take it, -1 send this one, 0 nothing.
 */
export function settleLock(mine, online, here, there) {
  if (!online) return mine && here > 0 ? -1 : 0;
  return !mine || there >= here ? 1 : -1;
}

/** When a lock chosen now counts from: after the one before it, even with a clock that runs behind. */
export const chosenAt = (now, before) => Math.max(now, before + 1);
