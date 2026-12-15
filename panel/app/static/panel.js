/* Поведение панели: меню на телефоне, таблицы-карточки, копирование, подсветка карточек, счётчики, исчезающие уведомления. */
(function () {
  var b = document.body, reduce = matchMedia('(prefers-reduced-motion: reduce)').matches;

  function setMenu(open) {
    b.classList.toggle('menu-open', open);
    document.querySelectorAll('[data-menu][aria-expanded]').forEach(function (x) { x.setAttribute('aria-expanded', open); });
  }
  document.addEventListener('click', function (e) {
    var m = e.target.closest('[data-menu]');
    if (m) { setMenu(!b.classList.contains('menu-open')); return; }
    if (b.classList.contains('menu-open') && e.target.closest('#side a')) setMenu(false);
    var c = e.target.closest('[data-copy]');
    if (c) {
      var t = c.getAttribute('data-copy');
      (navigator.clipboard ? navigator.clipboard.writeText(t) : Promise.reject()).then(function () {
        var o = c.innerHTML; c.textContent = 'Скопировано'; setTimeout(function () { c.innerHTML = o; }, 1200);
      }).catch(function () {});
    }
  });
  document.addEventListener('keydown', function (e) { if (e.key === 'Escape') setMenu(false); });

  // всплывающие окна (<dialog>): открыть, закрыть, клик по затемнению
  function closeDialog(d) { if (!d) return; if (reduce) { d.close(); return; } d.classList.add('closing'); setTimeout(function () { d.close(); d.classList.remove('closing'); }, 150); }
  document.querySelectorAll('dialog.modal').forEach(function (d) { d.addEventListener('cancel', function (e) { e.preventDefault(); closeDialog(d); }); });
  document.addEventListener('click', function (e) {
    var o = e.target.closest('[data-open-modal]');
    if (o) { var d = document.getElementById(o.getAttribute('data-open-modal')); if (d && d.showModal) { d.showModal(); var f = d.querySelector('input'); if (f) f.focus(); } return; }
    if (e.target.closest('[data-close]')) { closeDialog(e.target.closest('dialog')); return; }
    if (e.target.tagName === 'DIALOG') closeDialog(e.target);
    var r = e.target.closest('tr.rowlink');
    if (r && !e.target.closest('a,button,input,select,form,label,.grip')) location.href = r.getAttribute('data-href');
  });

  // мастер «Добавить сервер»: создаёт сервер, показывает команду установки и ждёт, пока агент выйдет на связь
  document.querySelectorAll('form[data-wizard]').forEach(function (form) {
    var dlg = form.closest('dialog'), step1 = dlg.querySelector('[data-step="1"]'), step2 = dlg.querySelector('[data-step="2"]'), timer = 0;
    dlg.addEventListener('close', function () { clearInterval(timer); });
    form.addEventListener('submit', function (e) {
      e.preventDefault();
      var err = form.querySelector('[data-error]'), btn = form.querySelector('button:not([type=button])'); err.hidden = true; btn.disabled = true;
      fetch(form.action, { method: 'POST', body: new FormData(form), credentials: 'same-origin' }).then(function (r) { return r.json(); }).then(function (j) {
        btn.disabled = false;
        if (!j.ok) { err.querySelector('[data-error-msg]').textContent = j.message || 'Не удалось создать сервер'; err.querySelector('[data-error-hint]').textContent = j.hint || ''; err.hidden = false; return; }
        step1.hidden = true; step2.hidden = false;
        step2.querySelector('[data-name]').textContent = j.name;
        step2.querySelector('[data-cmd]').textContent = j.command;
        step2.querySelector('[data-copy-cmd]').setAttribute('data-copy', j.command);
        step2.querySelector('[data-open]').setAttribute('href', '/admin/servers/' + j.server_id);
        var wait = step2.querySelector('[data-wait]');
        timer = setInterval(function () {
          fetch('/admin/servers/' + j.server_id + '/status', { credentials: 'same-origin' }).then(function (r) { return r.json(); }).then(function (st) {
            if (st.online) { wait.classList.add('done'); wait.querySelector('span').textContent = 'Агент подключён. Можно добавлять протоколы.'; clearInterval(timer); }
          }).catch(function () {});
        }, 3000);
      }).catch(function () { btn.disabled = false; err.querySelector('[data-error-msg]').textContent = 'Нет связи с панелью'; err.querySelector('[data-error-hint]').textContent = 'Проверьте интернет и повторите. Если сервер не создался, в списке его не будет.'; err.hidden = false; });
    });
  });
  addEventListener('resize', function () { if (innerWidth > 1023) setMenu(false); });

  // списки-таблицы: подписи столбцов берутся из заголовка, на телефоне строки становятся карточками
  document.querySelectorAll('.tablewrap table').forEach(function (t) {
    var h = t.querySelectorAll('thead th'); if (!h.length) return;
    var names = [].map.call(h, function (x) { return x.textContent.trim(); });
    t.classList.add('stack');
    t.querySelectorAll('tbody tr').forEach(function (r) {
      [].forEach.call(r.children, function (c, i) {
        c.setAttribute('data-label', c.colSpan > 1 ? '' : (names[i] || ''));
        if (!names[i] && c.querySelector('input[type=checkbox]')) c.classList.add('sel');
        if (!names[i] && c.querySelector('button,form')) c.classList.add('act');
        var v = document.createElement('div'); v.className = 'v';
        while (c.firstChild) v.appendChild(c.firstChild);
        c.appendChild(v);
      });
      var f = [].find.call(r.children, function (c) { return !c.classList.contains('sel') && c.getAttribute('data-label'); });
      if (f) f.classList.add('pri');
    });
  });

  // счётчики в карточках обзора: плавный набор числа
  if (!reduce) document.querySelectorAll('.stat .n').forEach(function (el) {
    if (el.childNodes.length !== 1 || el.firstChild.nodeType !== 3 || !/^\d{1,6}$/.test(el.textContent.trim())) return;
    var to = +el.textContent, t0 = performance.now();
    (function step(t) {
      var k = Math.min(1, (t - t0) / 600); el.textContent = Math.round(to * (1 - Math.pow(1 - k, 3)));
      if (k < 1) requestAnimationFrame(step);
    })(t0);
  });

  // уведомления: закрываются сами, когда дойдёт полоса; при наведении полоса стоит
  function dismiss(f) { f.classList.add('out'); setTimeout(function () { f.remove(); }, 260); }
  document.querySelectorAll('.flash.toast').forEach(function (f) {
    var bar = f.querySelector('.fl-bar'); if (bar) bar.addEventListener('animationend', function () { dismiss(f); });
    else setTimeout(function () { dismiss(f); }, 8000);
  });
  document.addEventListener('click', function (e) { var d = e.target.closest('[data-dismiss]'); if (d) dismiss(d.closest('.flash')); });



  var nav = function () { b.classList.add('navigating'); };

  // каскадное появление блоков
  document.querySelectorAll('.fade').forEach(function (el) {
    var i = [].indexOf.call(el.parentNode.children, el); el.style.setProperty('--i', Math.min(i, 9));
  });

  // подсветка рамки и фона карточки под курсором (только мышь; не чаще кадра)
  if (matchMedia('(hover: hover)').matches && !reduce) {
    var raf = 0, ev = null;
    document.addEventListener('pointermove', function (e) {
      ev = e; if (raf) return;
      raf = requestAnimationFrame(function () {
        raf = 0; var c = ev.target.closest && ev.target.closest('.card'); if (!c) return;
        var r = c.getBoundingClientRect();
        c.style.setProperty('--mx', (ev.clientX - r.left) + 'px'); c.style.setProperty('--my', (ev.clientY - r.top) + 'px');
      });
    }, { passive: true });
  }

  // график: перекрестие и подсказка со значениями дня
  function fmtBytes(n) { var u = ['Б', 'КиБ', 'МиБ', 'ГиБ', 'ТиБ'], i = 0; n = n || 0; while (n >= 1024 && i < 4) { n /= 1024; i++; } return (i ? n.toFixed(1) : Math.round(n)).toString().replace('.', ',') + ' ' + u[i]; }
  document.querySelectorAll('.chartbox[data-chart]').forEach(function (box) {
    var data = JSON.parse(box.getAttribute('data-chart')), svg = box.querySelector('svg'), tip = box.querySelector('.ctip'), line = box.querySelector('.cline');
    var last = -1, raf2 = 0, ev2 = null;
    box.addEventListener('pointermove', function (e) {
      ev2 = e; if (raf2 || data.length < 2) return;
      raf2 = requestAnimationFrame(function () {
        raf2 = 0;
        var r = svg.getBoundingClientRect(), b0 = box.getBoundingClientRect();
        var k = Math.max(0, Math.min(1, (ev2.clientX - r.left) / r.width)), i = Math.round(k * (data.length - 1)), x = r.left - b0.left + i / (data.length - 1) * r.width;
        line.style.transform = 'translateX(' + x + 'px)'; line.style.left = '0';
        if (i !== last) {
          var d = data[i]; last = i;
          tip.innerHTML = '<b>' + d.day.slice(8) + '.' + d.day.slice(5, 7) + '.' + d.day.slice(0, 4) + '</b><i style="background:var(--accent)"></i>получено ' + fmtBytes(d['in']) + '<br><i style="background:var(--warning)"></i>отдано ' + fmtBytes(d.out);
        }
        var w = tip.offsetWidth; tip.style.transform = 'translateX(' + Math.max(0, Math.min(b0.width - w, x - w / 2)) + 'px)'; tip.style.left = '0';
      });
    });
  });

  // палитра быстрого перехода: открывается кнопкой в меню
  var cmd = document.getElementById('cmdk');
  if (cmd) {
    var q = document.getElementById('cmdk-q'), list = document.getElementById('cmdk-list'), items = [], sel = 0;
    function collect() {
      items = [].map.call(document.querySelectorAll('#side a.nav'), function (a) { return { t: a.textContent.trim(), h: a.getAttribute('href'), ic: a.querySelector('svg') ? a.querySelector('svg').outerHTML : '', k: 'раздел' }; });
      document.querySelectorAll('tr.rowlink td a, .tablewrap td:first-child a[href]').forEach(function (a) {
        var t = a.textContent.trim(), h = a.getAttribute('href'); if (t && h && !items.some(function (x) { return x.h === h; })) items.push({ t: t, h: h, ic: '', k: 'открыть' });
      });
    }
    function draw() {
      var s = q.value.trim().toLowerCase(), shown = items.filter(function (x) { return !s || x.t.toLowerCase().indexOf(s) > -1; }).slice(0, 12); sel = Math.min(sel, Math.max(shown.length - 1, 0));
      list.innerHTML = shown.length ? '' : '<div class="none">Ничего не найдено</div>';
      shown.forEach(function (x, i) { var li = document.createElement('li'); li.className = i === sel ? 'sel' : ''; li.innerHTML = x.ic + '<span></span><small>' + x.k + '</small>'; li.querySelector('span').textContent = x.t; li.addEventListener('click', function () { location.href = x.h; }); li.addEventListener('pointermove', function () { sel = i; [].forEach.call(list.children, function (c, k) { c.classList.toggle('sel', k === i); }); }); list.appendChild(li); });
      list._shown = shown;
    }
    function openCmd() { collect(); q.value = ''; sel = 0; draw(); cmd.showModal(); q.focus(); }
    document.addEventListener('click', function (e) { if (e.target.closest('[data-cmdk-open]')) { setMenu(false); openCmd(); } });
    document.addEventListener('keydown', function (e) {
      if (!cmd.open) return;
      var n = (list._shown || []).length;
      if (e.key === 'ArrowDown') { e.preventDefault(); sel = (sel + 1) % Math.max(n, 1); draw(); }
      else if (e.key === 'ArrowUp') { e.preventDefault(); sel = (sel - 1 + n) % Math.max(n, 1); draw(); }
      else if (e.key === 'Enter' && n) { e.preventDefault(); nav(); location.href = list._shown[sel].h; }
    });
    q.addEventListener('input', function () { sel = 0; draw(); });
  }


  // QR-код страницы подписки (библиотека static/qr.js грузится только на странице пользователя)
  var qrUrl = '';
  document.addEventListener('click', function (e) {
    var q = e.target.closest('[data-qr]');
    if (q && window.qrcode) {
      qrUrl = q.getAttribute('data-qr');
      var qr = window.qrcode(0, 'M'); qr.addData(qrUrl); qr.make();
      document.getElementById('qrbox').innerHTML = qr.createSvgTag({ cellSize: 8, margin: 4, scalable: true });
      document.getElementById('qrurl').textContent = qrUrl;
      var d = document.getElementById('qrdlg'); if (d && d.showModal) d.showModal();
      return;
    }
    if (e.target.closest('[data-qr-copy]') && qrUrl && navigator.clipboard) {
      var b = e.target.closest('[data-qr-copy]'), o = b.textContent;
      navigator.clipboard.writeText(qrUrl).then(function () { b.textContent = 'Скопировано'; setTimeout(function () { b.textContent = o; }, 1200); });
      return;
    }
    if (e.target.closest('[data-qr-save]')) {
      var svg = document.querySelector('#qrbox svg'); if (!svg) return;
      var img = new Image(), size = 768, xml = new XMLSerializer().serializeToString(svg);
      img.onload = function () {
        var c = document.createElement('canvas'); c.width = c.height = size; var x = c.getContext('2d');
        x.fillStyle = '#fff'; x.fillRect(0, 0, size, size); x.imageSmoothingEnabled = false; x.drawImage(img, 0, 0, size, size);
        c.toBlob(function (blob) { var a = document.createElement('a'); a.href = URL.createObjectURL(blob); a.download = 'subscription-qr.png'; a.click(); setTimeout(function () { URL.revokeObjectURL(a.href); }, 2000); });
      };
      img.src = 'data:image/svg+xml;charset=utf-8,' + encodeURIComponent(xml);
    }
  });

  // отклик на действие: полоса перехода и «крутилка» на кнопке отправки
  addEventListener('pageshow', function () { b.classList.remove('navigating'); document.querySelectorAll('button.loading').forEach(function (x) { x.classList.remove('loading'); x.disabled = false; }); });
  document.addEventListener('click', function (e) {
    var a = e.target.closest('a[href]');
    if (!a || e.defaultPrevented || e.metaKey || e.ctrlKey || e.shiftKey || a.target || a.hasAttribute('download') || a.hasAttribute('data-open')) return;
    var h = a.getAttribute('href'); if (!h || h.charAt(0) === '#' || /^(https?:)?\/\//.test(h)) return;
    nav();
  });
  document.addEventListener('submit', function (e) {
    var f = e.target; if (e.defaultPrevented || f.hasAttribute('data-wizard')) return;
    nav();
    var btn = e.submitter || f.querySelector('button:not([type=button])');
    if (btn) setTimeout(function () { btn.classList.add('loading'); btn.disabled = true; }, 0);   // после отправки данных формы
  });

  // мини-панель срока подписки: календарь и пресеты «+1 день / +1 месяц / +1 год»
  function pad2(n) { return (n < 10 ? '0' : '') + n; }
  function ymd(d) { return d.getFullYear() + '-' + pad2(d.getMonth() + 1) + '-' + pad2(d.getDate()); }
  function parseYmd(v) { var m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(v || ''); return m ? new Date(+m[1], +m[2] - 1, +m[3]) : null; }
  function plusMonths(d, n) {
    var t = new Date(d.getFullYear(), d.getMonth() + n, 1), last = new Date(t.getFullYear(), t.getMonth() + 1, 0).getDate();
    t.setDate(Math.min(d.getDate(), last)); return t;
  }
  document.querySelectorAll('[data-expiry]').forEach(function (box) {
    var inp = box.querySelector('input[type=date]'), note = box.querySelector('[data-expiry-note]');
    function today() { var t = new Date(); return new Date(t.getFullYear(), t.getMonth(), t.getDate()); }
    function show() {
      var d = parseYmd(inp.value); if (!d || !note) return;
      var n = Math.round((d - today()) / 864e5);
      note.textContent = n > 0 ? 'осталось ' + n + ' дн.' : n === 0 ? 'заканчивается сегодня' : 'срок истёк ' + (-n) + ' дн. назад';
    }
    box.addEventListener('click', function (e) {
      var bt = e.target.closest('[data-add]'); if (!bt) return;
      var cur = parseYmd(inp.value), t = today(), base = cur && cur >= t ? cur : t, k = bt.getAttribute('data-add');
      inp.value = ymd(k === 'day' ? new Date(base.getFullYear(), base.getMonth(), base.getDate() + 1) : plusMonths(base, k === 'month' ? 1 : 12));
      show();
    });
    inp.addEventListener('input', show); show();
  });
})();

/* Живое обновление: блоки с data-live="имя" раз в 30 секунд подменяются свежей версией этой же страницы.
   Пропускается, пока вкладка скрыта, открыто окно или курсор стоит в поле ввода: введённое не пропадёт. */
(function () {
  if (!document.querySelector('[data-live]')) return;
  var busy = false;
  function tick() {
    var a = document.activeElement;
    if (busy || document.hidden || document.querySelector('dialog[open]') || (a && /^(INPUT|TEXTAREA|SELECT)$/.test(a.tagName))) return;
    busy = true;
    fetch(location.href, { credentials: 'same-origin', headers: { 'X-Live': '1' } }).then(function (r) { return r.ok ? r.text() : ''; }).then(function (t) {
      if (!t) return;
      var doc = new DOMParser().parseFromString(t, 'text/html');
      document.querySelectorAll('[data-live]').forEach(function (el) {
        var fresh = doc.querySelector('[data-live="' + el.getAttribute('data-live') + '"]');
        if (fresh) el.replaceWith(fresh);
      });
    }).catch(function () {}).then(function () { busy = false; });
  }
  var n = 0;  // пока идёт обновление агента (есть полоска data-upd) страница обновляется каждые 3 секунды, иначе раз в 30
  setInterval(function () { if (document.querySelector('[data-upd]') || ++n % 10 === 0) tick(); }, 3000);

  // страница, на которую навели курсор или коснулись, грузится заранее: переход по меню почти мгновенный
  var warmed = {};
  function warm(e) {
    var a = e.target.closest && e.target.closest('#side a.nav, .tabbar a');
    if (!a) return;
    var h = a.getAttribute('href');
    if (!h || warmed[h] || h === location.pathname) return;
    warmed[h] = 1;
    var l = document.createElement('link'); l.rel = 'prefetch'; l.href = h; document.head.appendChild(l);
  }
  document.addEventListener('pointerover', warm, { passive: true });
  document.addEventListener('touchstart', warm, { passive: true });

  // внутри приложения-оболочки (QPApp) можно сменить адрес панели
  if (window.QPApp && QPApp.changeAddress) {
    var addr = document.createElement('button');
    addr.type = 'button'; addr.className = 'ghost sm app-addr'; addr.textContent = 'Сменить адрес панели';
    addr.addEventListener('click', function () { if (confirm('Открыть другую панель? Вход в эту сохранится только на этом адресе.')) QPApp.changeAddress(); });
    var side = document.getElementById('side');
    if (side) side.appendChild(addr); else { addr.className += ' app-addr-solo'; document.body.appendChild(addr); }
    if (side && QPApp.hasSavedLogin && QPApp.hasSavedLogin()) {
      var forget = document.createElement('button');
      forget.type = 'button'; forget.className = 'ghost sm app-addr'; forget.textContent = 'Забыть сохранённый вход';
      forget.addEventListener('click', function () { QPApp.forgetLogin(); forget.remove(); });
      side.appendChild(forget);
    }
    // после «Выйти» приложение не должно тут же войти само по сохранённому паролю
    document.addEventListener('submit', function (e) {
      if (QPApp.loggedOut && /\/admin\/logout$/.test(e.target.getAttribute('action') || '')) QPApp.loggedOut();
    }, true);
  }

  // порядок серверов: перетаскивание строки за ручку, новый порядок сразу сохраняется
  var dragRow = null;
  document.addEventListener('dragstart', function (e) {
    var g = e.target.closest && e.target.closest('.mv .grip');
    if (!g) return;
    dragRow = g.closest('tr'); dragRow.classList.add('dragging');
    e.dataTransfer.effectAllowed = 'move'; e.dataTransfer.setData('text/plain', dragRow.getAttribute('data-sid'));
    try { e.dataTransfer.setDragImage(dragRow, 20, 20); } catch (x) {}
  });
  document.addEventListener('dragover', function (e) {
    if (!dragRow) return;
    var tr = e.target.closest && e.target.closest('tr[data-sid]');
    if (!tr || tr === dragRow) return;
    e.preventDefault();
    var after = e.clientY > tr.getBoundingClientRect().top + tr.offsetHeight / 2;
    tr.parentNode.querySelectorAll('.drop-before,.drop-after').forEach(function (x) { x.classList.remove('drop-before', 'drop-after'); });
    tr.classList.add(after ? 'drop-after' : 'drop-before');
    tr.parentNode.insertBefore(dragRow, after ? tr.nextSibling : tr);
  });
  document.addEventListener('dragend', function () {
    if (!dragRow) return;
    var rows = dragRow.parentNode.querySelectorAll('tr[data-sid]');
    dragRow.parentNode.querySelectorAll('.drop-before,.drop-after').forEach(function (x) { x.classList.remove('drop-before', 'drop-after'); });
    dragRow.classList.remove('dragging'); dragRow = null;
    var ids = Array.prototype.map.call(rows, function (r) { return +r.getAttribute('data-sid'); });
    fetch('/admin/servers/reorder', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ ids: ids }) })
      .then(function (r) { if (!r.ok) location.reload(); }).catch(function () { location.reload(); });
  });
})();

/* olcRTC: у провайдера звонков — только те транспорты, по которым он реально пропускает трафик (как в клиенте YPtun) */
(function () {
  var prov = document.getElementById('f_provider'), tr = document.getElementById('f_transport');
  if (!prov || !tr) return;
  var only = { salutejazz: ['datachannel'], mtslink: ['vp8channel'], vkcalls: ['vp8channel', 'seichannel', 'videochannel'] };
  var all = Array.prototype.map.call(tr.options, function (o) { return { v: o.value, t: o.text }; });
  function apply() {
    var ok = only[prov.value] || all.map(function (o) { return o.v; }), cur = tr.value;
    tr.innerHTML = '';
    all.forEach(function (o) {
      if (ok.indexOf(o.v) < 0) return;
      var e = document.createElement('option'); e.value = o.v; e.textContent = o.t; tr.appendChild(e);
    });
    tr.value = ok.indexOf(cur) >= 0 ? cur : ok[0];
  }
  prov.addEventListener('change', apply); apply();
})();

/* olcRTC, мультикомната: редактор дополнительных комнат кнопками. Значение хранится в скрытом поле f_extra_rooms
   строками «провайдер|транспорт|комната[|ключ]» - так его принимают панель и агент. */
(function () {
  var ed = document.getElementById('rooms_ed'), hid = document.getElementById('f_extra_rooms');
  if (!ed || !hid) return;
  var NL = String.fromCharCode(10), MAX = +ed.getAttribute('data-max') || 4;
  var PROV = [['jitsi', 'Jitsi'], ['telemost', 'Яндекс Телемост'], ['salutejazz', 'SaluteJazz'], ['mtslink', 'MTS Link'], ['vkcalls', 'VK Calls'], ['wbstream', 'WB Stream']];
  var TR = ['datachannel', 'vp8channel', 'seichannel', 'videochannel'];
  var ONLY = { salutejazz: ['datachannel'], mtslink: ['vp8channel'], vkcalls: ['vp8channel', 'seichannel', 'videochannel'] };
  var HINT = { jitsi: 'https://meet.jit.si/комната', telemost: 'ссылка на встречу или ID', salutejazz: 'ссылка с ?psw=… или код:пароль', mtslink: 'ссылка на встречу или ID', vkcalls: 'ссылка на звонок или ID', wbstream: 'ID комнаты' };
  var rows = [];

  hid.value.split(NL).forEach(function (l) {
    var p = l.trim().split('|');
    if (p.length >= 3) rows.push({ provider: p[0], transport: p[1], room: p[2], key: p[3] || '' });
  });

  function trFor(provider) { return ONLY[provider] || TR; }
  function sync() {
    hid.value = rows.filter(function (r) { return r.room.trim(); }).map(function (r) {
      var a = [r.provider, r.transport, r.room.trim()];
      if (r.key.trim()) a.push(r.key.trim());
      return a.join('|');
    }).join(NL);
  }
  function el(tag, cls, text) {
    var e = document.createElement(tag);
    if (cls) e.className = cls;
    if (text) e.textContent = text;
    return e;
  }
  function randomRoom() {
    var main = document.getElementById('f_room'), base = 'https://meet.jit.si';
    try { if (main && /^https?:/.test(main.value)) base = new URL(main.value).origin; } catch (x) {}
    var s = '', abc = 'abcdefghijklmnopqrstuvwxyz0123456789';
    for (var i = 0; i < 10; i++) s += abc.charAt(Math.floor(Math.random() * abc.length));
    return base + '/yptun-' + s;
  }
  function option(sel, value, text, cur) {
    var o = document.createElement('option');
    o.value = value; o.textContent = text || value; if (value === cur) o.selected = true;
    sel.appendChild(o);
  }

  function render() {
    ed.innerHTML = '';
    rows.forEach(function (r, i) {
      var box = el('div', 'room-row');
      var prov = el('select', 'r-prov'), tr = el('select', 'r-tr');
      PROV.forEach(function (p) { option(prov, p[0], p[1], r.provider); });
      function fillTr() {
        tr.innerHTML = '';
        var ok = trFor(r.provider);
        if (ok.indexOf(r.transport) < 0) r.transport = ok[0];
        ok.forEach(function (t) { option(tr, t, t, r.transport); });
      }
      fillTr();
      prov.addEventListener('change', function () { r.provider = prov.value; fillTr(); room.placeholder = HINT[r.provider] || ''; gen.style.display = r.provider === 'jitsi' ? '' : 'none'; sync(); });
      tr.addEventListener('change', function () { r.transport = tr.value; sync(); });
      var room = el('input', 'r-room'); room.value = r.room; room.placeholder = HINT[r.provider] || 'комната';
      room.addEventListener('input', function () { r.room = room.value; sync(); });
      var key = el('input', 'r-key'); key.value = r.key; key.placeholder = 'ключ (пусто - как у узла)';
      key.addEventListener('input', function () { r.key = key.value; sync(); });
      var act = el('div', 'r-actions');
      var gen = el('button', 'ghost sm', 'Создать'); gen.type = 'button'; gen.title = 'Придумать имя комнаты Jitsi (на том же сервере, что и основная)';
      gen.style.display = r.provider === 'jitsi' ? '' : 'none';
      gen.addEventListener('click', function () { r.room = randomRoom(); room.value = r.room; sync(); });
      var del = el('button', 'ghost sm', '✕'); del.type = 'button'; del.title = 'Убрать комнату'; del.setAttribute('aria-label', 'Убрать комнату');
      del.addEventListener('click', function () { rows.splice(i, 1); sync(); render(); });
      act.appendChild(gen); act.appendChild(del);
      box.appendChild(prov); box.appendChild(tr); box.appendChild(room); box.appendChild(key); box.appendChild(act);
      ed.appendChild(box);
    });
    var foot = el('div', 'r-foot');
    var add = el('button', 'ghost sm', '+ Добавить комнату'); add.type = 'button';
    add.disabled = rows.length >= MAX;
    add.addEventListener('click', function () {
      var last = rows[rows.length - 1];
      var r = { provider: last ? last.provider : 'jitsi', transport: last ? last.transport : 'datachannel', room: '', key: '' };
      if (r.provider === 'jitsi') r.room = randomRoom();
      rows.push(r); sync(); render();
    });
    foot.appendChild(add);
    foot.appendChild(el('span', 'hint', 'Комнат всего: ' + (rows.length + 1) + ' из ' + (MAX + 1) + ' (основная + дополнительные). После сохранения нажмите «Обновить агент» у сервера.'));
    ed.appendChild(foot);
  }
  render();
})();
