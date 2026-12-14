/* YPtun Panel — слой движения. Только оформление: логику панели (panel.js) не трогает.
   Параллакс фона (указатель + прокрутка), 3D-наклон и подсветка плиток, магнитные кнопки,
   счётчики, появление блоков при прокрутке. Всё отключается при prefers-reduced-motion,
   события только пассивные, анимация идёт в requestAnimationFrame и засыпает, когда нечего двигать. */
(() => {
  'use strict';
  const root = document.documentElement;
  const isPub = document.body.classList.contains('pub');

  /* ---------- тема ---------- */
  const themeButtons = document.querySelectorAll('[data-theme-toggle]');
  function setTheme(theme) {
    root.dataset.theme = theme;
    themeButtons.forEach(button => {
      button.setAttribute('aria-label', theme === 'light' ? 'Включить тёмную тему' : 'Включить светлую тему');
      button.setAttribute('aria-pressed', String(theme === 'light'));
    });
  }
  let stored = null;
  try { stored = localStorage.getItem('yptun-theme'); } catch { /* хранилище необязательно */ }
  setTheme(stored === 'light' || stored === 'dark' ? stored
    : (isPub && matchMedia('(prefers-color-scheme: light)').matches ? 'light' : 'dark'));
  themeButtons.forEach(button => button.addEventListener('click', () => {
    const theme = root.dataset.theme === 'light' ? 'dark' : 'light';
    root.classList.add('theme-fade');
    setTheme(theme);
    setTimeout(() => root.classList.remove('theme-fade'), 400);
    try { localStorage.setItem('yptun-theme', theme); } catch { /* хранилище необязательно */ }
  }));

  const reduce = matchMedia('(prefers-reduced-motion: reduce)');
  const finePointer = matchMedia('(hover: hover) and (pointer: fine)');
  const ambient = document.querySelector('.ambient');
  const scene = document.querySelector('.scene');
  const tiltCard = document.querySelector('.login');
  const bar = document.querySelector('.workspace-bar');
  const heads = document.querySelectorAll('.page-head');

  /* ---------- параллакс: общий цикл ---------- */
  const st = { tx: 0, ty: 0, x: 0, y: 0, cx: 0, cy: 0, tcx: 0, tcy: 0, sy: 0, raf: 0, cursor: false };
  function loop() {
    st.raf = 0;
    if (reduce.matches || document.hidden) return;
    st.x += (st.tx - st.x) * .07;
    st.y += (st.ty - st.y) * .07;
    st.cx += (st.tcx - st.cx) * .16;
    st.cy += (st.tcy - st.cy) * .16;
    const px = st.x.toFixed(4), py = st.y.toFixed(4);
    if (ambient) {
      ambient.style.setProperty('--px', px);
      ambient.style.setProperty('--py', py);
      ambient.style.setProperty('--sy', st.sy.toFixed(1));
      if (st.cursor) { ambient.style.setProperty('--cx', st.cx.toFixed(1) + 'px'); ambient.style.setProperty('--cy', st.cy.toFixed(1) + 'px'); }
    }
    if (scene) { scene.style.setProperty('--px', px); scene.style.setProperty('--py', py); }
    const settled = Math.abs(st.tx - st.x) < .0006 && Math.abs(st.ty - st.y) < .0006 &&
      Math.abs(st.tcx - st.cx) < .3 && Math.abs(st.tcy - st.cy) < .3;
    if (!settled) st.raf = requestAnimationFrame(loop);
  }
  const wake = () => { if (!st.raf && !reduce.matches) st.raf = requestAnimationFrame(loop); };

  let scRaf = 0;
  function onScroll() { if (!scRaf) scRaf = requestAnimationFrame(applyScroll); }
  function applyScroll() {
    scRaf = 0;
    st.sy = Math.min(window.scrollY, 2400);
    if (bar) bar.style.setProperty('--sp', (window.scrollY / Math.max(1, root.scrollHeight - window.innerHeight)).toFixed(3));
    if (bar) bar.classList.toggle('stuck', window.scrollY > 8);
    // заголовок страницы уходит вверх медленнее прокрутки и гаснет
    if (!reduce.matches) heads.forEach(h => {
      h.style.setProperty('--hy', (window.scrollY * .22).toFixed(1));
      h.style.setProperty('--ho', Math.max(0, 1 - window.scrollY / 420).toFixed(2));
    });
    wake();
  }
  window.addEventListener('scroll', onScroll, { passive: true });
  applyScroll();

  /* ---------- указатель: фон, наклон и подсветка плиток ---------- */
  const TILE = '.metric-tile, .stat, .srv, .mini a.m, .motion-tile';
  const GLOW = '.card, .metric-tile, .srv, .stat';
  let tile = null, glow = null, ev = null, evRaf = 0;

  function resetTile(el) {
    if (!el) return;
    el.classList.remove('tilting');
    ['--rx', '--ry', '--ox', '--oy'].forEach(p => el.style.removeProperty(p));
  }
  function frame() {
    evRaf = 0;
    if (!ev) return;
    const { clientX: x, clientY: y } = ev;
    if (glow) {
      const r = glow.getBoundingClientRect();
      glow.style.setProperty('--mx', (x - r.left).toFixed(0) + 'px');
      glow.style.setProperty('--my', (y - r.top).toFixed(0) + 'px');
    }
    if (tile) {
      const r = tile.getBoundingClientRect();
      const nx = Math.max(0, Math.min(1, (x - r.left) / r.width));
      const ny = Math.max(0, Math.min(1, (y - r.top) / r.height));
      const max = tile.classList.contains('metric-tile') ? 7 : 4;
      tile.style.setProperty('--rx', ((.5 - ny) * max).toFixed(2) + 'deg');
      tile.style.setProperty('--ry', ((nx - .5) * max * 1.3).toFixed(2) + 'deg');
      tile.style.setProperty('--ox', ((nx - .5) * 2).toFixed(3));
      tile.style.setProperty('--oy', ((ny - .5) * 2).toFixed(3));
    }
  }
  document.addEventListener('pointermove', e => {
    if (reduce.matches || e.pointerType === 'touch') return;
    st.tx = e.clientX / window.innerWidth - .5;
    st.ty = e.clientY / window.innerHeight - .5;
    st.tcx = e.clientX; st.tcy = e.clientY;
    if (ambient && !st.cursor) { st.cursor = true; st.cx = e.clientX; st.cy = e.clientY; ambient.classList.add('has-cursor'); }
    wake();
    const nextTile = e.target.closest ? e.target.closest(TILE) : null;
    const nextGlow = e.target.closest ? e.target.closest(GLOW) : null;
    if (nextTile !== tile) { resetTile(tile); tile = nextTile; if (tile && !tile.classList.contains('motion-tile')) tile.classList.add('motion-tile'); if (tile) tile.classList.add('tilting'); }
    glow = nextGlow;
    ev = e;
    if (!evRaf && (tile || glow)) evRaf = requestAnimationFrame(frame);
  }, { passive: true });
  root.addEventListener('pointerleave', () => {
    resetTile(tile); tile = null; glow = null; st.tx = 0; st.ty = 0; wake();
    if (ambient) ambient.classList.remove('has-cursor'); st.cursor = false;
  });
  document.addEventListener('pointerdown', e => { if (tile && e.pointerType !== 'touch') tile.classList.remove('tilting'); }, { passive: true });

  /* карточка входа наклоняется к указателю */
  if (tiltCard && finePointer.matches && !reduce.matches) {
    const wrap = tiltCard.closest('.login-wrap') || document;
    wrap.addEventListener('pointermove', e => {
      const x = e.clientX / window.innerWidth - .5, y = e.clientY / window.innerHeight - .5;
      tiltCard.style.setProperty('--rx', (-y * 6).toFixed(2) + 'deg');
      tiltCard.style.setProperty('--ry', (x * 8).toFixed(2) + 'deg');
    }, { passive: true });
    wrap.addEventListener('pointerleave', () => { tiltCard.style.removeProperty('--rx'); tiltCard.style.removeProperty('--ry'); });
  }

  /* магнитные кнопки: независимое свойство translate, не мешает hover-transform */
  const MAGNET = '.page-head .btn, .bigbtn, .login button, .workspace-tools .ghost';
  let magnet = null;
  document.addEventListener('pointermove', e => {
    if (reduce.matches || !finePointer.matches) return;
    const el = e.target.closest ? e.target.closest(MAGNET) : null;
    if (el !== magnet && magnet) { magnet.style.removeProperty('--mgx'); magnet.style.removeProperty('--mgy'); }
    magnet = el;
    if (!el) return;
    const r = el.getBoundingClientRect();
    el.style.setProperty('--mgx', ((e.clientX - r.left - r.width / 2) * .12).toFixed(1) + 'px');
    el.style.setProperty('--mgy', ((e.clientY - r.top - r.height / 2) * .22).toFixed(1) + 'px');
  }, { passive: true });

  document.addEventListener('visibilitychange', () => { if (!document.hidden) wake(); });

  /* ---------- появление блоков и счётчики ---------- */
  function countUp(el, delay) {
    const node = [...el.childNodes].find(n => n.nodeType === 3 && /\d/.test(n.nodeValue));
    if (!node) return;
    const m = node.nodeValue.match(/^(\D*)(\d{1,7})(\D*)$/);
    if (!m) return;
    const to = +m[2];
    if (to < 2) return;
    const t0 = performance.now() + delay;
    node.nodeValue = m[1] + '0' + m[3];
    (function step(t) {
      if (t < t0) return requestAnimationFrame(step);
      const k = Math.min(1, (t - t0) / 1100);
      node.nodeValue = m[1] + Math.round(to * (1 - Math.pow(1 - k, 4))) + m[3];
      if (k < 1) requestAnimationFrame(step);
    })(performance.now());
  }

  if (!reduce.matches && 'IntersectionObserver' in window) {
    root.classList.add('rv-on');
    const targets = [...document.querySelectorAll(
      'main .page-head, main .tabs, main .metric-tile, main .card:not(.fade):not(.flash), main .srv-grid > *, main .mini, main .bulk, main .pager')]
      .filter(el => !el.closest('dialog') && !el.closest('[data-rv]'));
    const seen = new Set();
    let order = 0;
    const show = el => {
      if (seen.has(el)) return;
      seen.add(el);
      el.style.setProperty('--rvd', Math.min(order++, 9) * 70 + 'ms');
      el.classList.add('in');
      el.querySelectorAll('[data-count]').forEach(c => countUp(c, 250));
      // после показа убираем атрибут: transform снова принадлежит наклону плиток
      setTimeout(() => { el.removeAttribute('data-rv'); el.style.removeProperty('--rvd'); }, 1900);
    };
    const io = new IntersectionObserver(entries => {
      entries.forEach(en => { if (en.isIntersecting) { io.unobserve(en.target); show(en.target); } });
    }, { rootMargin: '0px 0px -6% 0px', threshold: .01 });
    targets.forEach(el => { el.setAttribute('data-rv', ''); io.observe(el); });
    setTimeout(() => targets.forEach(show), 3500);  // страховка: контент не останется скрытым
    // новые блоки (живое обновление) уже без атрибута и видны сразу
  }  // при reduced-motion и без IntersectionObserver числа остаются как есть


  /* ---------- микро-эффекты ---------- */
  // ripple по нажатию кнопок (мышь, палец, перо)
  document.addEventListener('pointerdown', e => {
    if (reduce.matches) return;
    const b = e.target.closest ? e.target.closest('.btn, button:not(:disabled), .tabbar a') : null;
    if (!b || b.matches('.tabbar')) return;
    if (getComputedStyle(b).overflow === 'visible') return;
    const r = b.getBoundingClientRect(), s = Math.max(r.width, r.height) * 2.2;
    const d = document.createElement('span');
    d.className = 'ripple'; d.style.cssText = `--s:${s}px;--x:${e.clientX - r.left}px;--y:${e.clientY - r.top}px`;
    b.appendChild(d); setTimeout(() => d.remove(), 750);
  }, { passive: true });
  // меню выезжает один раз за сессию
  const side = document.querySelector('.side');
  if (side && !reduce.matches) {
    let seen = false;
    try { seen = sessionStorage.getItem('yptun-intro') === '1'; sessionStorage.setItem('yptun-intro', '1'); } catch { /* необязательно */ }
    if (!seen) { side.classList.add('nav-intro'); setTimeout(() => side.classList.remove('nav-intro'), 1800); }
  }
  // кнопка «Копировать»: короткая «отдача»
  document.addEventListener('click', e => {
    const c = e.target.closest && e.target.closest('[data-copy]');
    if (c && c.animate && !reduce.matches) c.animate([{ scale: 1 }, { scale: 1.12 }, { scale: 1 }], { duration: 380, easing: 'cubic-bezier(.34,1.56,.64,1)' });
  });

  const resetAll = () => {
    if (!reduce.matches) return;
    if (st.raf) cancelAnimationFrame(st.raf);
    st.raf = 0;
    resetTile(tile);
    root.classList.remove('rv-on');
    heads.forEach(h => { h.style.removeProperty('--hy'); h.style.removeProperty('--ho'); });
  };
  reduce.addEventListener('change', resetAll);
})();
