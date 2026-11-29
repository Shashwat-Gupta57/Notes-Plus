// Where deleted notes go: the apps' Bin. A note in it carries `trashed` (when, ms), which syncs with
// the note like `hidden`; how long they're kept is one setting for the account, at users/{uid}/bin =
// {days, at} (the newest `at` wins), kept in this browser too. Hidden notes' bin is in the hidden view.

import * as db from './db.js';
import * as account from './account.js';

export const DAYS = [0, 14, 30, 90, 180];
export const LABELS = ["Don't keep them (no bin)", '2 weeks', '30 days', '90 days', '6 months'];
export { expired, left } from './bin-rules.js';
import { expired } from './bin-rules.js';

/** A group note is left and a received one removed, as before: only my own notes go to the bin. */
export const takes = n => !n.groupId && !n.sharedFrom;
export const describe = days => LABELS[DAYS.indexOf(days)] || days + ' days';

const state = () => {
  try {
    const s = JSON.parse(localStorage.getItem('np_bin'));
    if (s && typeof s.days === 'number') return s;
  } catch { /* The default. */ }
  return { days: 30, at: 0 };
};
export const days = () => state().days;
const keep = s => { try { localStorage.setItem('np_bin', JSON.stringify(s)); } catch { /* Private window. */ } };

/** Deleted forever, with its files. */
export async function remove(uuid) {
  const n = await db.getNote(uuid);
  if (!n) return;
  if (!n.account || n.rev === 0) { await db.purgeNote(uuid); return; } // Nothing to tell an account.
  await db.putNote({ ...n, deleted: true, dirty: true });
}

/** Whatever has been there its time goes for good. Signed in, only after the account's setting is known. */
export async function sweep() {
  const d = days(), now = Date.now();
  for (const n of await db.allNotes()) if (!n.deleted && expired(n.trashed || 0, d, now)) await remove(n.uuid);
}

/** How long they're kept, here and on the account's other devices. */
export async function setDays(d) {
  const s = { days: d, at: Date.now() };
  keep(s);
  await push(s).catch(() => {}); // Offline: sent with the next sync.
  await sweep();
}

async function push(s) {
  const uid = account.uid();
  if (!uid || !s.at) return;
  const { db: fdb, D } = await account.load();
  await D.set(D.ref(fdb, `users/${uid}/bin`), { days: s.days, at: s.at });
}

/** The account's setting, then the sweep. */
export async function sync(uid) {
  const { db: fdb, D } = account.firebase();
  const r = (await D.get(D.ref(fdb, `users/${uid}/bin`))).val(), s = state();
  if (r && typeof r.days === 'number' && r.at > s.at) keep({ days: r.days, at: r.at });
  else if (s.at > ((r && r.at) || 0)) await push(s);
  await sweep();
}
