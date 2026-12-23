/* MultiClaude ortak kabuk: sayfa menüsü + Android köprüsü. Sayfa betiklerinden ÖNCE yüklenir. */
(function () {
  'use strict';
  var NA = window.AndroidBridge || null;
  var KEY = 'multiclaude.v1';
  var page = (location.pathname.split('/').pop() || 'multiclaude.html');
  var classic = page === 'klasik.html';

  function read() {
    try { var s = JSON.parse(localStorage.getItem(KEY)); if (s && typeof s === 'object') return s; } catch (e) {}
    return {};
  }
  function write(s) {
    var v = JSON.stringify(s);
    if (v === localStorage.getItem(KEY)) return false;
    localStorage.setItem(KEY, v);
    return true;
  }
  function slotNo(id) { var m = /^slot-(\d+)$/.exec(id || ''); return m ? +m[1] : 0; }

  /* Cihazdaki gerçek slotları ortak hesap listesine yansıtır. */
  function sync(native) {
    if (!native || !Array.isArray(native.slots) || !native.slots.length) return false;
    var s = read(), now = Date.now();
    var old = Array.isArray(s.accounts) ? s.accounts : [];
    var byId = {};
    native.slots.forEach(function (x) { byId['slot-' + x.id] = x; });

    function merge(a, x) {
      var name = x.name || ('Hesap ' + x.id);
      if (a.mcName === undefined || a.mcName !== name) a.name = name; /* cihazda değişti */
      a.mcName = name;
      if (!a.email) a.email = String(x.code || ('s' + x.id)).toLowerCase() + '@cihaz.yerel';
      if (x.resetAt > now) {
        a.status = 'limited'; a.cooldownUntil = x.resetAt; a.usage = a.limit;
        a.cooldownTotal = x.resetAt - (x.resetStartAt || now); a.mcLimit = true;
      } else if (a.mcLimit) {
        a.status = 'active'; a.cooldownUntil = null; a.usage = 0; a.mcLimit = false;
      }
      if (x.needsAuth && a.status === 'active') { a.status = 'suspended'; a.mcAuth = true; }
      else if (!x.needsAuth && a.mcAuth) { if (a.status === 'suspended') a.status = 'active'; a.mcAuth = false; }
      a.history = Array.isArray(a.history) && a.history.length === 14 ? a.history : [0,0,0,0,0,0,0,0,0,0,0,0,0,0];
      a.history[13] = a.usage;
      return a;
    }

    var list = [], seen = {};
    old.forEach(function (a) { if (byId[a.id]) { list.push(merge(a, byId[a.id])); seen[a.id] = 1; } });
    native.slots.forEach(function (x) {
      var id = 'slot-' + x.id;
      if (seen[id]) return;
      list.push(merge({ id: id, plan: 'pro', usage: 0, limit: 450, status: 'active', hue: (x.id - 1) % 8,
        cooldownUntil: null, cooldownTotal: 0, createdAt: now, lastActive: now, region: '', tags: [], notes: '', budget: 25 }, x));
    });
    s.accounts = list;
    if (!list.some(function (a) { return a.id === s.activeId; })) s.activeId = list[0].id;
    return write(s);
  }

  function nativeState() {
    try { return JSON.parse(NA.getStateJson()); } catch (e) { return null; }
  }

  /* Cihaz sayacı yalnızca kullanıcının az önceki bir işlemiyle silinir; sayfaların otomatik sıfırlamaları silemez. */
  var lastInput = 0;
  ['pointerdown', 'keydown'].forEach(function (t) {
    window.addEventListener(t, function () { lastInput = Date.now(); }, true);
  });

  /* Sayfada yapılan ad değişikliği ve limit sıfırlamayı cihaza geri yazar. */
  function pushBack() {
    var native = nativeState(); if (!native) return;
    var s = read(), slots = {};
    (native.slots || []).forEach(function (x) { slots['slot-' + x.id] = x; });
    (s.accounts || []).forEach(function (a) {
      var x = slots[a.id]; if (!x) return;
      if (a.name && a.mcName === x.name && a.name !== x.name) {
        NA.updateSlotMeta(x.id, a.name, x.tag || 'Genel');
      }
      if (a.mcLimit && a.status === 'active' && x.resetAt > Date.now() && Date.now() - lastInput < 5000) NA.setTimer(x.id, 0);
    });
  }

  function announce() {
    window.dispatchEvent(new StorageEvent('storage', { key: KEY, newValue: localStorage.getItem(KEY) }));
  }

  function say(msg) { if (NA && NA.toast) NA.toast(msg); }

  if (NA && !classic) {
    sync(nativeState());
    window.onNativeState = function (json) {
      try { if (sync(JSON.parse(json))) announce(); } catch (e) {}
    };
    /* Sayfa örnek veri, içe aktarma veya sıfırlama ile listeyi değiştirirse gerçek hesaplara dön. */
    setInterval(function () {
      pushBack();
      var extra = (read().accounts || []).some(function (a) { return !slotNo(a.id); });
      if (sync(nativeState())) {
        announce();
        if (extra) say('Uygulamada hesaplar cihazdaki yuvalardan gelir');
      }
    }, 1500);
    window.addEventListener('pagehide', pushBack);

    /* Gerçek oturum gerektiren eylemler uygulamanın kendi işlevlerine yönlendirilir. */
    document.addEventListener('click', function (e) {
      var el = e.target.closest && e.target.closest('[data-action],[data-view],#addAccBtn');
      if (!el) return;
      var action = el.getAttribute('data-action'), id = el.getAttribute('data-id');
      var stop = function () { e.preventDefault(); e.stopImmediatePropagation(); };
      if ((action === 'chat-open' || action === 'drawer-chat') && slotNo(id)) {
        stop(); NA.openSlot(slotNo(id), '');
      } else if (action === 'nav' && el.getAttribute('data-view') === 'chat') {
        var active = slotNo(read().activeId) || 1;
        stop(); NA.openSlot(active, '');
      } else if (action === 'acc-new' || el.id === 'addAccBtn') {
        stop();
        if ((read().accounts || []).length >= 12) return say('En fazla 12 hesap eklenebilir');
        NA.addSlot(); say('Yeni hesap eklendi');
      } else if (action === 'acc-delete' || action === 'drawer-delete' || action === 'bulk-delete') {
        stop(); say('Hesap sayısı Ayarlar bölümünden azaltılır'); location.href = 'klasik.html#ayarlar';
      }
    }, true);

    /* WebView blob indirmelerini kendisi kaydedemez: içeriği uygulamaya aktar. */
    var click = HTMLAnchorElement.prototype.click;
    var save = function (a) {
      var name = a.getAttribute('download') || 'multiclaude.txt';
      fetch(a.href).then(function (r) { return r.blob(); }).then(function (b) {
        return b.text().then(function (t) { NA.saveTextFile(name, b.type || 'text/plain', t); });
      }).catch(function () { say('Dosya kaydedilemedi'); });
    };
    HTMLAnchorElement.prototype.click = function () {
      if (this.hasAttribute('download') && this.href.indexOf('blob:') === 0) return save(this);
      return click.call(this);
    };
  }

  /* ---- Sayfa menüsü ---- */
  document.addEventListener('DOMContentLoaded', function () {
    var items = [
      ['multiclaude.html', 'Hesap merkezi'],
      ['multiclaude-konsol.html', 'Konsol'],
      ['multiclaude-analitik.html', 'Analitik'],
      ['multiclaude-otomasyon.html', 'Otomasyon']
    ];
    if (NA) items.push(['klasik.html', 'Klasik panel (oturum ve sayaçlar)'],
      ['klasik.html#indirilenler', 'İndirilenler'], ['klasik.html#ayarlar', 'Ayarlar']);

    var css = document.createElement('style');
    css.textContent =
      '#mc-tab{position:fixed;right:0;top:50%;z-index:10000;width:22px;height:56px;border:0;border-radius:12px 0 0 12px;background:#B85C3E;color:#fff;font:700 16px system-ui;cursor:pointer;opacity:.85;padding:0}' +
      '#mc-menu{position:fixed;right:28px;top:50%;transform:translateY(-50%);z-index:10000;display:none;flex-direction:column;gap:2px;padding:8px;min-width:220px;max-height:80vh;overflow:auto;background:#221B16;border:1px solid #4A3A2E;border-radius:14px;box-shadow:0 18px 50px -12px #000}' +
      '#mc-menu.on{display:flex}' +
      '#mc-menu a,#mc-menu button{color:#F0EEE6;background:none;border:0;text-align:left;text-decoration:none;font:500 13px system-ui;padding:10px 12px;border-radius:9px;cursor:pointer}' +
      '#mc-menu a:hover,#mc-menu button:hover,#mc-menu a[aria-current]{background:#D9775733}' +
      '#mc-menu small{color:#A99A89;font:11px/1.4 system-ui;padding:8px 12px;border-top:1px solid #3B2E25}';
    document.head.appendChild(css);

    var menu = document.createElement('nav');
    menu.id = 'mc-menu';
    items.forEach(function (it) {
      var a = document.createElement('a');
      a.href = it[0]; a.textContent = it[1];
      if (it[0] === page) a.setAttribute('aria-current', 'page');
      menu.appendChild(a);
    });
    if (NA) {
      var home = document.createElement('button');
      var label = function () { home.textContent = 'Açılış ekranı: ' + (localStorage.getItem('mc.home') === 'klasik' ? 'Klasik' : 'Yeni'); };
      home.onclick = function () {
        localStorage.setItem('mc.home', localStorage.getItem('mc.home') === 'klasik' ? 'yeni' : 'klasik'); label();
      };
      label(); menu.appendChild(home);
      var note = document.createElement('small');
      note.textContent = 'Konsol yanıtları, grafikler, kullanım sayıları ve otomasyon çalıştırmaları simülasyondur. Gerçek Claude oturumu “Sohbet” ile açılır.';
      menu.appendChild(note);
    }
    var tab = document.createElement('button');
    tab.id = 'mc-tab'; tab.type = 'button'; tab.textContent = '‹';
    tab.setAttribute('aria-label', 'Sayfa menüsü');
    tab.onclick = function (e) { e.stopPropagation(); menu.classList.toggle('on'); };
    document.addEventListener('click', function (e) { if (!menu.contains(e.target)) menu.classList.remove('on'); }, true);
    if (NA && !classic) {
      var real = document.createElement('button');
      real.textContent = 'Aktif hesapla gerçek Claude oturumu';
      real.onclick = function () { NA.openSlot(slotNo(read().activeId) || 1, ''); };
      menu.insertBefore(real, menu.firstChild);
    }
    var wrap = page === 'multiclaude-konsol.html' && document.querySelector('.composer-wrap');
    if (wrap) {
      var sim = document.createElement(NA ? 'button' : 'div');
      sim.textContent = NA ? 'Yanıtlar simülasyondur · Gerçek Claude oturumunu aç ›' : 'Yanıtlar simülasyondur, gerçek Claude değildir.';
      sim.style.cssText = 'display:block;width:100%;margin-top:6px;background:none;border:0;color:#A99A89;font:11px system-ui;text-align:center';
      if (NA) sim.onclick = function () { NA.openSlot(slotNo(read().activeId) || 1, ''); };
      wrap.appendChild(sim);
    }
    document.body.appendChild(menu); document.body.appendChild(tab);

    if (classic) {
      if (location.hash === '#ayarlar' && window.openSettings) window.openSettings();
      if (location.hash === '#indirilenler' && window.openDownloads) window.openDownloads();
    }
  });

  if (NA && page === 'multiclaude.html' && !sessionStorage.getItem('mc.started')) {
    sessionStorage.setItem('mc.started', '1');
    if (localStorage.getItem('mc.home') === 'klasik') location.replace('klasik.html');
  }
})();
