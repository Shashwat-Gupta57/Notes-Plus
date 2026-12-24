// Every page of the website: the top bar, the theme, buttons that fill like a scribble, copy buttons,
// and what version.json says about the current release.
(function () {
  const root = document.documentElement;
  const calm = matchMedia('(prefers-reduced-motion: reduce)');
  const all = (s, f) => document.querySelectorAll(s).forEach(f);

  // ------------------------------------------------------------------- top bar
  const top = document.querySelector('.top');
  const menu = document.querySelector('.menu');
  let last = scrollY;
  const onScroll = () => {
    const y = scrollY;
    top.classList.toggle('solid', y > 40);
    if (Math.abs(y - last) < 6) return;
    top.classList.toggle('away', y > last && y > 200);
    last = y;
  };
  addEventListener('scroll', onScroll, { passive: true });
  onScroll();
  const open = on => {
    top.classList.toggle('open', on);
    menu.setAttribute('aria-expanded', on);
    document.body.style.overflow = on ? 'hidden' : '';
  };
  menu.addEventListener('click', () => open(!top.classList.contains('open')));
  all('.top nav a', a => a.addEventListener('click', () => open(false)));
  addEventListener('keydown', e => { if (e.key === 'Escape' && top.classList.contains('open')) { open(false); menu.focus(); } });

  // --------------------------------------------------------------------- theme
  // The other theme spreads out from the button, like ink into paper.
  all('[data-theme-toggle]', b => b.addEventListener('click', () => {
    const next = root.dataset.theme === 'dark' ? 'light' : 'dark';
    const set = () => {
      root.dataset.theme = next;
      try { localStorage.setItem('np_site_theme', next); } catch (e) { /* this visit only */ }
      dispatchEvent(new Event('np-theme'));
    };
    if (!document.startViewTransition || calm.matches) return set();
    const r = b.getBoundingClientRect(), x = r.left + r.width / 2, y = r.top + r.height / 2;
    const far = Math.hypot(Math.max(x, innerWidth - x), Math.max(y, innerHeight - y));
    document.startViewTransition(set).ready.then(() => root.animate(
      { clipPath: [`circle(0 at ${x}px ${y}px)`, `circle(${far}px at ${x}px ${y}px)`] },
      { duration: 700, easing: 'cubic-bezier(.5,0,.2,1)', pseudoElement: '::view-transition-new(root)' })).catch(() => {});
  }));

  // ------------------------------------------------------------------- buttons
  const SCRIBBLE = 'M-12 22 30-8 6 48 74-10 36 70 116-10 78 72 158-10 120 72 200-8 162 72 214 14 196 74';
  all('.btn', b => b.insertAdjacentHTML('beforeend',
    `<svg viewBox="0 0 200 60" preserveAspectRatio="none" aria-hidden="true"><path pathLength="1" d="${SCRIBBLE}"/></svg>`));

  all('[data-copy]', b => b.addEventListener('click', () => {
    navigator.clipboard.writeText(b.dataset.copy).then(() => {
      b.textContent = 'Copied';
      setTimeout(() => { b.textContent = 'Copy'; }, 1800);
    });
  }));

  // -------------------------------------------------------------- this release
  // data-href="desktop.url", data-text="desktop.versionName" and data-sum="desktop.sha256" name a value
  // in version.json. Until it's here (or if it never comes) the links go to the latest GitHub release.
  const at = (o, path) => path.split('.').reduce((v, k) => (v == null ? v : v[k]), o);
  fetch('https://raw.githubusercontent.com/Shashwat-Gupta57/Notes-Plus/master/version.json', { cache: 'no-cache' })
    .then(r => { if (!r.ok) throw new Error('HTTP ' + r.status); return r.json(); })
    .then(v => {
      window.npVersion = v.versionName;
      all('[data-href]', a => { const u = at(v, a.dataset.href); if (/^https:/.test(u || '')) a.href = u; });
      all('[data-text]', e => { const t = at(v, e.dataset.text); if (t) e.textContent = t; });
      all('[data-sum]', e => {
        const t = at(v, e.dataset.sum);
        if (!t) return;
        e.querySelector('code').textContent = t;
        e.querySelector('[data-copy]').dataset.copy = t;
        e.hidden = false;
      });
    })
    .catch(e => console.warn('This release is unknown for now:', e));
})();
