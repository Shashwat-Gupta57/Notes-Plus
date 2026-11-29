/**
 * The apps' HiddenNotes.resolve: whether a note is hidden, given this browser's copy, the account's, and
 * what was chosen here since (null: nothing). `catchUp`: the copy may come from a version that didn't
 * know of hiding, so hidden on either side is hidden.
 */
export function resolveHidden(local, remote, pending, catchUp) {
  if (pending !== null) return pending;
  return catchUp ? local || remote : remote;
}
