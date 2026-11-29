// Notes+ on the web: the notes app (no vaults, no chat), kept in this browser and synced with
// the phone and PC when signed in.
//
//   #/            the notes
//   #/n/<uuid>    a note
//   #/new/<TYPE>  a new note
//   #/account     the account
//   #/s/<token>   a note shared by link (no account needed)
//   #/j/<token>   an invite to a shared note

import * as account from './account.js';
import * as sync from './sync.js';
import * as reminders from './reminders.js';
import { hasModal, closeTop, toast, dialog, button, h, snackbar } from './ui.js';
import { homeScreen } from './home.js';
import { accountScreen, VERSION } from './account-ui.js';
import { openEditor } from './editor.js';
import { sharedNoteScreen, joinScreen } from './share-ui.js';
import { forType as textEditors } from './ed-text.js';
import { mindMapEditor } from './ed-mindmap.js';
import { sketchEditor } from './ed-sketch.js';
import { audioEditor } from './ed-audio.js';
import { ultimateEditor } from './ed-ultimate.js';
import { MINDMAP, SKETCH, AUDIO, ULTIMATE, KINDS } from './model.js';

const app = document.getElementById('app');
let current = null;
let routing = Promise.resolve();

const implFor = type => (type === MINDMAP ? mindMapEditor : type === SKETCH ? sketchEditor : type === AUDIO ? audioEditor : type === ULTIMATE ? ultimateEditor
  : textEditors[type] || textEditors.TEXT);

/** Shows `screen` in place of the current one, leaving the address as it is. */
// A screen shown over the notes without a route of its own (the gallery): no Ctrl+K over it.
let covered = false;

export function present(make) {
  covered = true;
  routing = routing.then(async () => {
    if (current && current.leave) {
      try { await current.leave(); } catch (e) { console.warn(e); }
    }
    current = make(() => route());
    app.replaceChildren(current.el);
    window.scrollTo(0, 0);
  });
}

export function go(hash) {
  if (location.hash === hash) route();
  else location.hash = hash;
}

function route() {
  covered = false;
  routing = routing.then(async () => {
    const hash = location.hash || '#/';
    if (current && current.leave) {
      try { await current.leave(); } catch (e) { console.warn(e); }
    }
    current = null;
    let screen = null;
    let m;
    if ((m = /^#\/n\/([0-9a-f]{32})$/.exec(hash))) {
      screen = await openEditor({ uuid: m[1] }, implFor, go);
      if (!screen) { history.replaceState(null, '', '#/'); screen = homeScreen(go); }
    } else if ((m = /^#\/new\/([A-Z]+)$/.exec(hash)) && KINDS.some(k => k.type === m[1])) {
      screen = await openEditor({ type: m[1] }, implFor, go);
    } else if ((m = /^#\/s\/([A-Za-z0-9_-]+)$/.exec(hash))) {
      screen = await sharedNoteScreen(m[1], implFor, go);
    } else if ((m = /^#\/j\/([A-Za-z0-9_-]+)$/.exec(hash))) {
      screen = await joinScreen(m[1], go);
    } else if (hash === '#/talken-admin') {
      location.href = '../talken-admin/';
      return;
    } else if (hash === '#/account') {
      screen = accountScreen(go);
    } else {
      screen = homeScreen(go);
    }
    current = screen;
    app.replaceChildren(screen.el);
    window.scrollTo(0, 0);
  }).catch(e => {
    console.error(e);
    toast('Something went wrong opening that');
  });
}

window.addEventListener('hashchange', route);

async function openCommands() {
  const [{ openPalette }, home, db, templates] = await Promise.all([
    import('./palette.js'), import('./home.js'), import('./db.js'), import('./templates.js')]);
  const notes = (await db.allNotes()).filter(n => !n.deleted && !n.trashed && !n.hidden); // Hidden notes never show here.
  const folders = [...new Set(notes.map(n => n.folder).filter(Boolean))].sort((a, b) => a.localeCompare(b, undefined, { sensitivity: 'base' }));
  openPalette(notes, {
    folders,
    current: current && current.noteUuid ? current.noteUuid : null,
    open: uuid => go('#/n/' + uuid),
    create: type => go('#/new/' + type),
    fromTemplate: async t => {
      const n = templates.copyOf(t, t.title, false, account.uid());
      await db.putNote(n);
      sync.schedule();
      go('#/n/' + n.uuid);
    },
    filter: type => { home.showHome(type); go('#/'); },
    search: () => { home.showHome(null, true); go('#/'); },
    account: () => go('#/account'),
    shortcuts: () => dialog({ title: 'Keyboard shortcuts', width: 440, content: h('div.shortcuts', ...[
      ['Ctrl+K', 'Search notes and commands'], ['Ctrl+N', 'New note'], ['Ctrl+F', 'Search the grid'],
      ['Ctrl+Enter', 'Tick a list item'], ['Ctrl+D', 'A list item\'s day'], ['Esc', 'Back'],
    ].map(([k, what]) => h('div', h('kbd', k), ' ', what))) }),
  });
}

document.addEventListener('keydown', e => {
  // Ctrl+K: notes and commands, on the notes and in a note only.
  if ((e.ctrlKey || e.metaKey) && (e.key === 'k' || e.key === 'K') && !hasModal() && !covered
      && /^(#\/?|#\/n\/[0-9a-f]{32}|#\/new\/[A-Z]+)?$/.test(location.hash)) {
    e.preventDefault();
    openCommands();
    return;
  }
  if (hasModal()) {
    if (e.key === 'Escape') { e.preventDefault(); closeTop(); }
    return;
  }
  if (current && current.onKey && current.onKey(e)) return;
  if (e.key === 'Escape' && (location.hash || '#/') !== '#/') {
    const t = e.target;
    if (t && t.tagName === 'INPUT' && t.type === 'search') return;
    e.preventDefault();
    go('#/');
  }
});

// Leaving the tab (or hiding it): whatever is open saves, and the account hears about it.
document.addEventListener('visibilitychange', () => {
  if (document.visibilityState === 'hidden') {
    if (current && current.flush) current.flush();
    sync.schedule(300);
  } else {
    sync.schedule(300);
  }
});
window.addEventListener('pagehide', () => { if (current && current.flush) current.flush(); });

const PRIMARY_VERSION_URL = 'https://releases.talken.in/version.json';
const FALLBACK_VERSION_URL = 'https://raw.githubusercontent.com/Shashwat-Gupta57/Notes-Plus/master/version.json';

function parseVer(v) {
  return String(v || '').split('.').map(x => parseInt(x, 10) || 0);
}

function isNewer(remote, local) {
  const r = parseVer(remote), l = parseVer(local);
  for (let i = 0; i < Math.max(r.length, l.length); i++) {
    const a = r[i] || 0, b = l[i] || 0;
    if (a !== b) return a > b;
  }
  return false;
}

let updateNotified = false;

export async function forceWebUpdate() {
  try {
    if ('serviceWorker' in navigator) {
      const registrations = await navigator.serviceWorker.getRegistrations();
      for (const reg of registrations) {
        await reg.unregister();
      }
    }
    if ('caches' in window) {
      const keys = await caches.keys();
      for (const k of keys) {
        await caches.delete(k);
      }
    }
  } catch (_) {}
  const url = new URL(window.location.href);
  url.searchParams.set('v', Date.now());
  window.location.href = url.toString();
}

function recordCheckTelemetry(httpDateHeader) {
  try {
    if (localStorage.getItem('np_telemetry_opt_out') === 'true') return;
    let today = '';
    if (httpDateHeader) {
      try {
        const d = new Date(httpDateHeader);
        if (!isNaN(d.getTime())) today = d.toISOString().slice(0, 10);
      } catch (_) {}
    }
    if (!today) today = new Date().toISOString().slice(0, 10);

    const DB_URL = 'https://notes-plus-88985-default-rtdb.asia-southeast1.firebasedatabase.app';
    const ua = navigator.userAgent || '';
    const os = ua.includes('Windows') ? 'Windows' : ua.includes('Android') ? 'Android' : ua.includes('Mac') ? 'macOS' : ua.includes('Linux') ? 'Linux' : 'Web';
    let themeMode = 'system';
    try { themeMode = localStorage.getItem('np_theme') || 'system'; } catch (_) {}

    // Increment global platform daily check count
    const globalCheckUrl = `${DB_URL}/stats/checks/${today}/web.json`;
    fetch(globalCheckUrl)
      .then(r => r.json())
      .then(c => {
        const count = (typeof c === 'number' ? c : 0) + 1;
        fetch(globalCheckUrl, { method: 'PUT', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(count) }).catch(() => {});
      }).catch(() => {});

    // If signed in, update user's daily check count and client diagnostics
    const uid = account.uid();
    if (uid) {
      // Signed in, through the account's own connection: the rules let only me write my row.
      account.load().then(async ({ db, D }) => {
        const ref = D.ref(db, `stats/users/${uid}`);
        const snap = await D.get(ref);
        const u = snap.exists() ? snap.val() : {};
        const checks = u.checks || {};
        checks[today] = (checks[today] || 0) + 1;
        await D.update(ref, {
          uid,
          displayName: account.name() || u.displayName || 'Notes+ User',
          photoUrl: account.photo() || u.photoUrl || '',
          email: account.email() || u.email || '',
          platform: 'Web Desktop',
          version: VERSION,
          os,
          theme: themeMode,
          lastActiveDate: today,
          checks,
          totalChecks: (u.totalChecks || 0) + 1,
        });
        // The admin panel's directory: who this account is and how it signs in.
        const entry = { login: account.isGoogle() ? 'google' : 'email' };
        if (account.name()) entry.name = account.name().slice(0, 100);
        if (account.email()) entry.email = account.email();
        await D.update(D.ref(db, `directory/${uid}`), entry);
      }).catch(() => {});
    }
  } catch (_) {}
}

export async function checkForWebUpdate(interactive = false) {
  // Multi-tab coordination: Prevent duplicate counts if multiple tabs are open simultaneously
  const now = Date.now();
  const lastCheck = parseInt(localStorage.getItem('np_last_update_check') || '0', 10);
  if (!interactive && (now - lastCheck) < 550 * 1000) {
    return;
  }

  const endpoints = [PRIMARY_VERSION_URL, FALLBACK_VERSION_URL];
  for (const url of endpoints) {
    try {
      const res = await fetch(`${url}?t=${Date.now()}`, { cache: 'no-store' });
      if (!res.ok) continue;
      const data = await res.json();
      
      // Successfully completed: record telemetry using NTS/HTTP date and stamp lock
      localStorage.setItem('np_last_update_check', String(Date.now()));
      recordCheckTelemetry(res.headers.get('date'));

      // The web's own release when it differs from Android's (an Android-only fix bumps only Android).
      const remoteVer = (data.web && data.web.versionName) || data.versionName;
      if (remoteVer && isNewer(remoteVer, VERSION)) {
        if (!updateNotified || interactive) {
          updateNotified = true;
          dialog({
            title: `Notes+ v${remoteVer} is available`,
            message: `A new version of Notes+ is out!\n\n${data.changelog ? data.changelog + '\n\n' : ''}Tap "Update Now" to load the latest version immediately.`,
            buttons: [
              { text: 'Later', kind: 'text' },
              { text: 'Update Now', kind: 'filled', onClick: forceWebUpdate }
            ]
          });
        }
        return;
      } else if (interactive) {
        toast(`Notes+ is up to date (v${VERSION})`);
        return;
      }
      return;
    } catch (_) {}
  }
  if (interactive) toast("Couldn't check for updates");
}

// PWA installation state
let deferredInstallPrompt = null;
window.addEventListener('beforeinstallprompt', e => {
  e.preventDefault();
  deferredInstallPrompt = e;
  window.dispatchEvent(new CustomEvent('np-can-install'));
});

window.addEventListener('appinstalled', () => {
  deferredInstallPrompt = null;
  window.dispatchEvent(new CustomEvent('np-installed'));
  toast('Notes+ is now installed as an app!');
});

export function canInstallPwa() {
  return !!deferredInstallPrompt;
}

export async function promptPwaInstall() {
  if (!deferredInstallPrompt) {
    dialog({
      title: 'Install Notes+ Web App',
      message: 'To install Notes+ on your device:\n\n• On iOS (Safari): Tap the Share button (⎋) and select "Add to Home Screen".\n• On Desktop (Chrome / Edge): Click the Install icon in the address bar (or menu ⋮ > "Install Notes+").\n• On Android: Tap menu (⋮) > "Install app" or "Add to Home screen".',
      buttons: [{ text: 'Got it' }]
    });
    return false;
  }
  deferredInstallPrompt.prompt();
  const choice = await deferredInstallPrompt.userChoice;
  deferredInstallPrompt = null;
  if (choice.outcome === 'accepted') {
    toast('Installing Notes+…');
    return true;
  }
  return false;
}

/**
 * A new version took over (its service worker): this page still runs the old code. On the grid it
 * reloads at once; in a note, after saving, when asked (never under someone typing).
 */
function reloadOnUpdate() {
  if (!('serviceWorker' in navigator) || !navigator.serviceWorker.controller) return; // First visit: nothing old.
  let reloading = false;
  navigator.serviceWorker.addEventListener('controllerchange', () => {
    if (reloading) return;
    if (!/^#\/(n|new)\//.test(location.hash)) {
      reloading = true;
      location.reload();
      return;
    }
    snackbar('Notes+ was updated', 'Reload', async () => {
      reloading = true;
      try { if (current && current.flush) await current.flush(); } catch { /* Reload anyway. */ }
      location.reload();
    });
  });
}

/**
 * Up to 19.7, a note made in the first seconds after opening (before the account had loaded) was
 * kept only in this browser and never synced. Once per account, those are offered to it.
 */
async function offerStranded() {
  const uid = account.uid();
  const asked = 'np_stranded_asked_' + uid;
  // Signing in on the account screen: that screen asks the same question itself.
  if (!uid || localStorage.getItem(asked) || location.hash.startsWith('#/account')) return;
  localStorage.setItem(asked, '1');
  const count = await sync.localCount();
  if (!count) return;
  dialog({
    title: `${count} note${count === 1 ? ' isn’t' : 's aren’t'} in your account`,
    message: `${count === 1 ? 'It was' : 'They were'} made in this browser but never synced to your phone and PC. Add ${count === 1 ? 'it' : 'them'} now?`,
    buttons: [{ text: 'Keep only here' }, { text: 'Add to account', onClick: () => sync.adoptLocal(uid) }],
  });
}

async function boot() {
  reloadOnUpdate();
  route();
  checkForWebUpdate();
  reminders.start(uuid => go('#/n/' + uuid)); // List items' reminders, while the app is open.
  // Back online: an account that couldn't load offline comes back, and what was saved here syncs.
  window.addEventListener('online', async () => {
    await account.restore();
    if (account.uid()) sync.startLive();
    sync.schedule(0);
  });
  await account.restore();
  if (account.uid()) {
    sync.startLive();
    sync.schedule(0); // Notes made while the account was loading go up now.
    offerStranded();
  }
  account.observe(() => {
    if (account.uid()) sync.startLive(); else sync.stopLive();
    offerStranded();
    // Signed in from a link ("Sign in to save" / "to join"): back to the link.
    const back = sessionStorage.getItem('np_return');
    if (account.uid() && back) {
      sessionStorage.removeItem('np_return');
      go(back);
    }
  });
  setInterval(() => sync.schedule(0), 5 * 60 * 1000);
  setInterval(checkForWebUpdate, 600 * 1000); // 600s periodic update & active session check
}

boot();
