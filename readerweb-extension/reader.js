(function () {
  'use strict';

  var $ = function (id) { return document.getElementById(id); };

  var PREFS_KEY = 'readerweb_ext_prefs';
  var KEY_SERVER = 'readerweb_server';
  var KEY_TOKEN = 'readerweb_token';
  var FONTS = {
    sans: '-apple-system, "PingFang SC", "Microsoft YaHei", "Noto Sans CJK SC", sans-serif',
    serif: '"Songti SC", "SimSun", "Noto Serif CJK SC", serif',
    kai: '"Kaiti SC", "KaiTi", "STKaiti", serif',
    hei: '"PingFang SC", "Microsoft YaHei", "Noto Sans CJK SC", sans-serif'
  };
  var THEMES = ['phone', 'auto', 'light', 'dark', 'sepia', 'green', 'custom'];
  var DEFAULT_PREFS = {
    theme: 'phone', font: 'sans', fontSize: 19, lineHeight: 1.95, pageWidth: 760, focusMode: true,
    customBg: '#f5ecd9', customFg: '#3a2f24', customAccent: '#8b5e34',
    phoneBg: '#f5ecd9', phoneFg: '#3a2f24', phoneAccent: '#8b5e34'
  };
  var prefs = Object.assign({}, DEFAULT_PREFS);
  var prefsUpdatedAt = 0;
  var prefsHasLocal = false;
  var prefsDirty = false;
  var prefsPushTimer = 0;
  var prefsSyncBusy = false;
  var PREFS_PUSH_DELAY_MS = 250;

  var serverUrl = '';
  var token = '';
  var layout = { top: 56, pager: 56 };
  var resizeTimer = 0;
  var toastTimer = 0;
  var aloudCheckTimer = 0;
  var dockTimer = 0;
  var CHROME_IDLE_MS = 5000;

  var state = {
    view: 'shelf',
    books: [],
    filter: '',
    book: null,
    chapters: [],
    tocButtons: [],
    marks: { phone: null, web: null },
    currentIndex: null,
    chapterTitle: '',
    paragraphs: [],
    paraCount: 0,
    loadSeq: 0,
    saveTimer: 0,
    pollTimer: 0,
    aloudEl: null,
    aloudPage: -1,
    aloudActive: false,
    aloudFollow: true,
    aloud: null,
    aloudLoading: false,
    aloudLoadAt: 0,
    aloudGlobal: null,
    aloudGuard: null,
    aloudControlBusy: false,
    aloudStartBusy: false,
    aloudBarVisible: false,
    chromeVisible: false,
    chromeHideTimer: 0,
    syncGuardUntil: 0,
    syncing: false,
    pinned: false,
    pipWindow: null,
    suppressScroll: false,
    pageStarts: null
  };

  // ---------- 基础工具 ----------

  function normalizeServer(input) {
    var v = (input || '').trim();
    if (!v) return '';
    if (!/^https?:\/\//i.test(v)) v = 'http://' + v;
    try {
      var u = new URL(v);
      return u.protocol + '//' + u.host;
    } catch (e) {
      return '';
    }
  }

  function storageGet(keys) {
    return new Promise(function (resolve) {
      try {
        if (typeof chrome !== 'undefined' && chrome.storage && chrome.storage.local) {
          chrome.storage.local.get(keys, function (res) { resolve(res || {}); });
        } else {
          var out = {};
          keys.forEach(function (k) { out[k] = localStorage.getItem(k) || ''; });
          resolve(out);
        }
      } catch (e) {
        resolve({});
      }
    });
  }

  function storageSet(obj) {
    return new Promise(function (resolve) {
      try {
        if (typeof chrome !== 'undefined' && chrome.storage && chrome.storage.local) {
          chrome.storage.local.set(obj, function () { resolve(); });
        } else {
          Object.keys(obj).forEach(function (k) { localStorage.setItem(k, obj[k] || ''); });
          resolve();
        }
      } catch (e) {
        resolve();
      }
    });
  }

  function clampNumber(value, min, max, fallback) {
    var n = Number(value);
    if (!isFinite(n)) return fallback;
    return Math.min(max, Math.max(min, n));
  }

  // 谁读得更靠前：章节更大优先，同章内按段落起始偏移比较（两端都以段首为锚点）
  function isAhead(ai, ap, bi, bp) {
    if (ai !== bi) return ai > bi;
    return ap > bp;
  }

  function toast(message) {
    if (!message) return;
    var el = $('toast');
    el.textContent = message;
    el.hidden = false;
    clearTimeout(toastTimer);
    toastTimer = setTimeout(function () { el.hidden = true; }, 2400);
  }

  // ---------- 偏好 ----------

  function loadPrefs() {
    try {
      var raw = localStorage.getItem(PREFS_KEY);
      if (!raw) return;
      var stored = JSON.parse(raw);
      if (!stored || typeof stored !== 'object') return;
      prefsHasLocal = true;
      prefsUpdatedAt = Number(stored.updatedAt) || 0;
      var theme = stored.theme;
      // 旧版「手机跟随」存成 theme='custom' + themeManual=false，三色缓存在 custom*：迁移到 theme='phone'
      if (theme === 'custom' && stored.themeManual !== true) {
        prefs.theme = 'phone';
        if (!stored.phoneBg && normalizeHex(stored.customBg)) stored.phoneBg = stored.customBg;
        if (!stored.phoneFg && normalizeHex(stored.customFg)) stored.phoneFg = stored.customFg;
        if (!stored.phoneAccent && normalizeHex(stored.customAccent)) stored.phoneAccent = stored.customAccent;
      } else if (THEMES.indexOf(theme) >= 0) {
        prefs.theme = theme;
      }
      if (FONTS[stored.font]) prefs.font = stored.font;
      prefs.fontSize = Math.round(clampNumber(stored.fontSize, 14, 32, DEFAULT_PREFS.fontSize));
      prefs.lineHeight = clampNumber(stored.lineHeight, 1.4, 2.8, DEFAULT_PREFS.lineHeight);
      prefs.pageWidth = clampNumber(stored.pageWidth, 560, 1100, DEFAULT_PREFS.pageWidth);
      prefs.focusMode = stored.focusMode !== false;
      var v;
      if ((v = normalizeHex(stored.customBg))) prefs.customBg = v;
      if ((v = normalizeHex(stored.customFg))) prefs.customFg = v;
      if ((v = normalizeHex(stored.customAccent))) prefs.customAccent = v;
      if ((v = normalizeHex(stored.phoneBg))) prefs.phoneBg = v;
      if ((v = normalizeHex(stored.phoneFg))) prefs.phoneFg = v;
      if ((v = normalizeHex(stored.phoneAccent))) prefs.phoneAccent = v;
      prefsDirty = stored.dirty === true;
    } catch (e) { /* 忽略损坏的本地设置 */ }
  }

  function savePrefs() {
    try {
      localStorage.setItem(PREFS_KEY, JSON.stringify({
        theme: prefs.theme,
        font: prefs.font,
        fontSize: prefs.fontSize,
        lineHeight: prefs.lineHeight,
        pageWidth: prefs.pageWidth,
        focusMode: prefs.focusMode,
        customBg: prefs.customBg,
        customFg: prefs.customFg,
        customAccent: prefs.customAccent,
        phoneBg: prefs.phoneBg,
        phoneFg: prefs.phoneFg,
        phoneAccent: prefs.phoneAccent,
        updatedAt: prefsUpdatedAt,
        dirty: prefsDirty
      }));
    } catch (e) {}
  }

  // ---------- 自定义配色 ----------

  var CUSTOM_THEME_VARS = [
    '--bg', '--fg', '--muted', '--line', '--line-soft', '--card',
    '--sidebar', '--sidebar-hover', '--sidebar-active', '--bar',
    '--aloud-bg', '--accent', '--accent-fg'
  ];

  function normalizeHex(value) {
    var m = /^#?([0-9a-f]{3}|[0-9a-f]{6})$/i.exec(String(value == null ? '' : value).trim());
    if (!m) return '';
    var h = m[1].toLowerCase();
    if (h.length === 3) h = h[0] + h[0] + h[1] + h[1] + h[2] + h[2];
    return '#' + h;
  }

  function hexRgb(hex) {
    var value = normalizeHex(hex);
    if (!value) return null;
    var n = parseInt(value.slice(1), 16);
    return [(n >> 16) & 255, (n >> 8) & 255, n & 255];
  }

  function rgbToHex(rgb) {
    var out = '#';
    for (var i = 0; i < 3; i++) {
      var s = Math.max(0, Math.min(255, Math.round(rgb[i]))).toString(16);
      out += s.length < 2 ? '0' + s : s;
    }
    return out;
  }

  // 在 a、b 两色间按 weightB 取混合色（weightB 为 b 的权重）
  function mixHex(a, b, weightB) {
    var ca = hexRgb(a) || [255, 255, 255];
    var cb = hexRgb(b) || [0, 0, 0];
    var w = Math.max(0, Math.min(1, weightB));
    return rgbToHex([
      ca[0] + (cb[0] - ca[0]) * w,
      ca[1] + (cb[1] - ca[1]) * w,
      ca[2] + (cb[2] - ca[2]) * w
    ]);
  }

  function rgbaHex(hex, alpha) {
    var c = hexRgb(hex) || [0, 0, 0];
    return 'rgba(' + c[0] + ',' + c[1] + ',' + c[2] + ',' + alpha + ')';
  }

  function hexLuminance(hex) {
    var c = hexRgb(hex) || [255, 255, 255];
    return (0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2]) / 255;
  }

  function clearCustomTheme(root) {
    for (var i = 0; i < CUSTOM_THEME_VARS.length; i++) {
      root.style.removeProperty(CUSTOM_THEME_VARS[i]);
    }
    root.style.colorScheme = '';
  }

  // 手机主题/自定义主题都只设背景/文字/强调三色，其余边框、次要文字、侧栏等由三色混合派生
  function applyDerivedTheme(root, bgRaw, fgRaw, accentRaw) {
    var bg = normalizeHex(bgRaw) || DEFAULT_PREFS.customBg;
    var fg = normalizeHex(fgRaw) || DEFAULT_PREFS.customFg;
    var accent = normalizeHex(accentRaw) || DEFAULT_PREFS.customAccent;
    var s = root.style;
    s.setProperty('--bg', bg);
    s.setProperty('--fg', fg);
    s.setProperty('--muted', mixHex(bg, fg, 0.58));
    s.setProperty('--line', mixHex(bg, fg, 0.16));
    s.setProperty('--line-soft', mixHex(bg, fg, 0.08));
    s.setProperty('--card', mixHex(bg, fg, 0.02));
    s.setProperty('--sidebar', mixHex(bg, fg, 0.05));
    s.setProperty('--sidebar-hover', rgbaHex(fg, 0.1));
    s.setProperty('--sidebar-active', rgbaHex(accent, 0.14));
    s.setProperty('--bar', rgbaHex(bg, 0.92));
    s.setProperty('--aloud-bg', rgbaHex(accent, 0.16));
    s.setProperty('--accent', accent);
    s.setProperty('--accent-fg', hexLuminance(accent) > 0.55 ? '#111111' : '#ffffff');
    s.colorScheme = hexLuminance(bg) < 0.5 ? 'dark' : 'light';
  }

  function applyCustomTheme(root) {
    applyDerivedTheme(root, prefs.customBg, prefs.customFg, prefs.customAccent);
  }

  function applyPhoneTheme(root) {
    applyDerivedTheme(
      root,
      prefs.phoneBg || DEFAULT_PREFS.phoneBg,
      prefs.phoneFg || DEFAULT_PREFS.phoneFg,
      prefs.phoneAccent || DEFAULT_PREFS.phoneAccent
    );
  }

  function applyPrefs() {
    var root = document.documentElement;
    clearCustomTheme(root);
    delete root.dataset.theme;
    if (prefs.theme === 'phone') {
      applyPhoneTheme(root);
    } else if (prefs.theme !== 'auto') {
      root.dataset.theme = prefs.theme;
      if (prefs.theme === 'custom') applyCustomTheme(root);
    }
    root.style.setProperty('--reader-size', prefs.fontSize + 'px');
    root.style.setProperty('--reader-line', String(prefs.lineHeight));
    root.style.setProperty('--reader-width', prefs.pageWidth + 'px');
    root.style.setProperty('--reader-font', FONTS[prefs.font] || FONTS.sans);
    state.pageStarts = null;
  }

  function syncSettingsUI() {
    $('fontSizeRange').value = String(prefs.fontSize);
    $('lineHeightRange').value = String(prefs.lineHeight);
    $('pageWidthRange').value = String(prefs.pageWidth);
    $('fontSizeVal').textContent = prefs.fontSize + 'px';
    $('lineHeightVal').textContent = String(parseFloat(prefs.lineHeight.toFixed(2)));
    $('pageWidthVal').textContent = prefs.pageWidth + 'px';
    Array.prototype.forEach.call(document.querySelectorAll('#themeChips .chip'), function (el) {
      el.classList.toggle('active', el.dataset.theme === prefs.theme);
    });
    Array.prototype.forEach.call(document.querySelectorAll('#fontChips .chip'), function (el) {
      el.classList.toggle('active', el.dataset.font === prefs.font);
    });
    var colorRow = $('customColorRow');
    if (colorRow) colorRow.hidden = prefs.theme !== 'custom';
    $('customBg').value = normalizeHex(prefs.customBg) || DEFAULT_PREFS.customBg;
    $('customFg').value = normalizeHex(prefs.customFg) || DEFAULT_PREFS.customFg;
    $('customAccent').value = normalizeHex(prefs.customAccent) || DEFAULT_PREFS.customAccent;
  }

  // 调整背景/字体/字号等时保持当前阅读位置不跳
  // opts.derived：由手机配色/远端偏好推导出来，不回写/不推送；opts.remote：远端同步已保存过
  function updatePrefs(mutator, opts) {
    opts = opts || {};
    var anchor = null;
    if (state.view === 'reader' && state.currentIndex != null && state.paragraphs.length) {
      anchor = currentCharPos();
    }
    mutator();
    applyPrefs();
    syncSettingsUI();
    if (!opts.remote) {
      if (!opts.derived) {
        prefsHasLocal = true;
        prefsDirty = true;
        schedulePushPrefs();
      }
      savePrefs();
    }
    if (anchor != null) {
      requestAnimationFrame(function () {
        if (state.view !== 'reader' || state.currentIndex == null) return;
        restoreScroll(anchor);
        updateNav();
        scheduleSave(600, true);
        scheduleAloudFollowCheck();
      });
    }
  }

  // ---------- 连接与 API ----------

  function setConn(ok) {
    var dot = $('connDot');
    dot.classList.toggle('on', !!ok);
    dot.classList.toggle('off', ok === false);
    var label = serverUrl ? serverUrl.replace(/^https?:\/\//, '') + (ok === false ? ' · 未连接' : '') : '未连接';
    $('serverLabel').textContent = label;
  }

  function showLogin(message) {
    $('loginServer').value = serverUrl ? serverUrl.replace(/^https?:\/\//, '') : '';
    $('loginPassword').value = '';
    $('loginError').hidden = !message;
    $('loginError').textContent = message || '';
    $('loginOverlay').hidden = false;
    if (serverUrl) $('loginPassword').focus();
    else $('loginServer').focus();
  }

  function hideLogin() {
    $('loginOverlay').hidden = true;
    $('loginError').hidden = true;
  }

  async function doLogin(e) {
    if (e) e.preventDefault();
    var server = normalizeServer($('loginServer').value);
    var password = $('loginPassword').value.trim();
    if (!server) {
      $('loginError').textContent = '请输入手机地址，例如 192.168.1.5:11222';
      $('loginError').hidden = false;
      return;
    }
    if (!password && !token) {
      $('loginError').textContent = '请输入手机 Web看书 页面上的 4 位访问密码';
      $('loginError').hidden = false;
      return;
    }
    $('loginSubmit').disabled = true;
    try {
      var newToken = '';
      if (password) {
        var resp;
        try {
          resp = await fetch(server + '/api/auth', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ password: password })
          });
        } catch (err) {
          throw new Error('无法连接手机服务，请检查地址与局域网');
        }
        var data = null;
        try { data = await resp.json(); } catch (err2) { /* 非 JSON */ }
        if (resp.status === 401) throw new Error('密码错误');
        if (!resp.ok) throw new Error((data && data.error) || ('HTTP ' + resp.status));
        if (!data || !data.token) throw new Error('手机端版本过旧，请先更新手机上的 legado');
        newToken = data.token;
      } else {
        // 只改了手机地址（内网 IP 变化）：用已保存的登录凭证验证新地址，不用重新输密码
        var check;
        try {
          check = await fetch(server + '/api/books', {
            headers: { 'Authorization': 'Bearer ' + token }
          });
        } catch (err3) {
          throw new Error('无法连接手机服务，请检查地址与局域网');
        }
        if (!check.ok) throw new Error('登录已失效，请输入访问密码');
        newToken = token;
      }
      serverUrl = server;
      token = newToken;
      await storageSet({ readerweb_server: serverUrl, readerweb_token: token });
      hideLogin();
      await loadBooks();
    } catch (err) {
      $('loginError').textContent = err.message || '连接失败';
      $('loginError').hidden = false;
    } finally {
      $('loginSubmit').disabled = false;
    }
  }

  async function api(path, options) {
    options = options || {};
    if (!serverUrl) {
      var noServer = new Error('未连接手机服务');
      noServer.unauthorized = true;
      showLogin();
      throw noServer;
    }
    var headers = Object.assign({}, options.headers || {});
    if (options.body && !headers['Content-Type']) headers['Content-Type'] = 'application/json';
    if (token) headers['Authorization'] = 'Bearer ' + token;
    var resp;
    try {
      resp = await fetch(serverUrl + path, Object.assign({}, options, { headers: headers }));
    } catch (e) {
      setConn(false);
      throw new Error('无法连接手机服务');
    }
    var data = null;
    try { data = await resp.json(); } catch (e) { /* 非 JSON 响应 */ }
    if (resp.status === 401) {
      token = '';
      storageSet({ readerweb_token: '' });
      setConn(false);
      showLogin('登录已过期，请重新输入密码');
      var err = new Error('unauthorized');
      err.unauthorized = true;
      throw err;
    }
    if (!resp.ok) {
      throw new Error((data && data.error) || ('HTTP ' + resp.status));
    }
    setConn(true);
    return data;
  }

  // ---------- 书架 ----------

  function renderBooks() {
    var list = $('bookList');
    list.replaceChildren();
    var filter = state.filter;
    var books = state.books.filter(function (book) {
      if (!filter) return true;
      var text = ((book.name || '') + ' ' + (book.author || '')).toLowerCase();
      return text.indexOf(filter) >= 0;
    });
    if (!books.length) {
      var empty = document.createElement('div');
      empty.className = 'side-empty';
      empty.textContent = state.books.length ? '没有匹配的书' : '书架为空';
      list.appendChild(empty);
      return;
    }
    books.forEach(function (book) {
      var item = document.createElement('button');
      item.type = 'button';
      item.className = 'book-item' + (state.book && state.book.bookUrl === book.bookUrl ? ' active' : '');
      var name = document.createElement('div');
      name.className = 'book-name';
      name.textContent = book.name || book.bookUrl;
      var meta = document.createElement('div');
      meta.className = 'book-meta';
      var pieces = [];
      if (book.author) pieces.push(book.author);
      var total = book.totalChapterNum || 0;
      var pct = total > 0 ? Math.min(100, Math.round(((book.durChapterIndex || 0) / total) * 100)) : 0;
      if (total > 0) pieces.push(pct + '%');
      if (book.durChapterTitle) pieces.push(book.durChapterTitle);
      meta.textContent = pieces.join(' · ');
      item.appendChild(name);
      item.appendChild(meta);
      if (total > 0) {
        var bar = document.createElement('div');
        bar.className = 'book-progress';
        var fill = document.createElement('span');
        fill.style.width = pct + '%';
        bar.appendChild(fill);
        item.appendChild(bar);
      }
      item.addEventListener('click', function () { openBook(book); });
      list.appendChild(item);
    });
  }

  async function loadBooks() {
    try {
      var data = await api('/api/books');
      state.books = (data && data.books) || [];
      renderBooks();
      syncPhoneStyle();
      syncPrefsFromServer();
    } catch (e) {
      if (!e.unauthorized) toast(e.message + '，可在「设置」中调整后重连');
    }
  }

  // 手机端当前阅读配色：只更新「手机」主题缓存；当前正用手机主题时立即重绘
  function applyPhoneStyle(data) {
    if (!data) return;
    var bg = normalizeHex(data.bg);
    var fg = normalizeHex(data.fg);
    var accent = normalizeHex(data.accent);
    var changed = (bg && bg !== prefs.phoneBg) || (fg && fg !== prefs.phoneFg) || (accent && accent !== prefs.phoneAccent);
    if (!changed) return;
    if (bg) prefs.phoneBg = bg;
    if (fg) prefs.phoneFg = fg;
    if (accent) prefs.phoneAccent = accent;
    if (prefs.theme === 'phone') updatePrefs(function () {}, { derived: true });
    else savePrefs();
  }

  async function syncPhoneStyle() {
    if (!serverUrl || !token) return;
    try {
      var data = await api('/api/style');
      applyPhoneStyle(data);
    } catch (e) { /* 离线或旧版手机端无此接口：保留缓存的手机配色 */ }
  }

  // ---------- 阅读偏好跨端同步（网页端与浏览器扩展共用服务端 /api/prefs） ----------

  function prefsPayload() {
    return {
      theme: prefs.theme,
      font: prefs.font,
      fontSize: prefs.fontSize,
      lineHeight: prefs.lineHeight,
      pageWidth: prefs.pageWidth,
      customBg: prefs.customBg,
      customFg: prefs.customFg,
      customAccent: prefs.customAccent,
      focusMode: prefs.focusMode
    };
  }

  function schedulePushPrefs() {
    clearTimeout(prefsPushTimer);
    prefsPushTimer = setTimeout(function () {
      prefsPushTimer = 0;
      pushPrefsNow();
    }, PREFS_PUSH_DELAY_MS);
  }

  async function pushPrefsNow() {
    clearTimeout(prefsPushTimer);
    prefsPushTimer = 0;
    if (!serverUrl || !token || prefsSyncBusy) return;
    prefsSyncBusy = true;
    try {
      var data = await api('/api/prefs', { method: 'POST', body: JSON.stringify(prefsPayload()) });
      if (data && data.updatedAt) {
        prefsUpdatedAt = Number(data.updatedAt) || prefsUpdatedAt;
        prefsDirty = false;
        prefsHasLocal = true;
        savePrefs();
      }
    } catch (e) { /* 离线/旧版手机端无此接口：保留 dirty，下次重试 */ } finally {
      prefsSyncBusy = false;
    }
  }

  function applyServerPrefs(data) {
    if (!data || !data.prefs) return;
    var p = data.prefs;
    var anchor = state.view === 'reader' && state.currentIndex != null ? currentCharPos() : null;
    if (THEMES.indexOf(p.theme) >= 0) prefs.theme = p.theme;
    if (FONTS[p.font]) prefs.font = p.font;
    if (typeof p.fontSize === 'number' && isFinite(p.fontSize)) prefs.fontSize = Math.round(clampNumber(p.fontSize, 14, 32, prefs.fontSize));
    if (typeof p.lineHeight === 'number' && isFinite(p.lineHeight)) prefs.lineHeight = clampNumber(p.lineHeight, 1.4, 2.8, prefs.lineHeight);
    if (typeof p.pageWidth === 'number' && isFinite(p.pageWidth)) prefs.pageWidth = Math.round(clampNumber(p.pageWidth, 560, 1100, prefs.pageWidth));
    var c;
    if ((c = normalizeHex(p.customBg))) prefs.customBg = c;
    if ((c = normalizeHex(p.customFg))) prefs.customFg = c;
    if ((c = normalizeHex(p.customAccent))) prefs.customAccent = c;
    if (typeof p.focusMode === 'boolean' && p.focusMode !== prefs.focusMode) {
      prefs.focusMode = p.focusMode;
      var btn = $('btnFocus');
      if (btn) btn.textContent = prefs.focusMode ? '退出专注' : '专注';
      if (state.view === 'reader') {
        document.body.classList.toggle('focus-mode', !!prefs.focusMode);
        clearChromeHideTimer();
        state.chromeVisible = false;
        state.aloudBarVisible = false;
        $('sidebar').classList.remove('reveal');
        $('pager').classList.remove('reveal');
        applyChromeReveal();
        measureLayout();
        updateRightDock();
      }
    }
    prefsUpdatedAt = Number(data.updatedAt) || 0;
    prefsDirty = false;
    prefsHasLocal = true;
    savePrefs();
    applyPrefs();
    syncSettingsUI();
    if (anchor != null && state.view === 'reader' && state.currentIndex != null) {
      requestAnimationFrame(function () {
        if (state.view !== 'reader' || state.currentIndex == null) return;
        restoreScroll(anchor);
        updateNav();
        updateRightDock();
        scheduleSave(600, true);
        scheduleAloudFollowCheck();
      });
    }
  }

  async function syncPrefsFromServer() {
    if (!serverUrl || !token || prefsSyncBusy) return;
    if (prefsDirty) { await pushPrefsNow(); return; }
    prefsSyncBusy = true;
    try {
      var data = await api('/api/prefs');
      var ta = data ? (Number(data.updatedAt) || 0) : 0;
      if (!ta) {
        // 服务端还没有记录：把本机已有设置作为初始值上传
        prefsSyncBusy = false;
        if (prefsHasLocal) await pushPrefsNow();
        return;
      }
      if (data.prefs && ta > prefsUpdatedAt) applyServerPrefs(data);
    } catch (e) { /* 忽略偏好拉取失败 */ } finally {
      prefsSyncBusy = false;
    }
  }

  // ---------- 目录 / 位置 / 设置面板 ----------

  function closePanels() {
    closeToc();
    closeSettings();
    closePos();
  }

  function renderToc() {
    var list = $('tocList');
    list.replaceChildren();
    state.tocButtons = [];
    state.chapters.forEach(function (chapter, i) {
      var btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'toc-item';
      btn.textContent = chapter.title || ('第 ' + (i + 1) + ' 章');
      btn.addEventListener('click', function () {
        closeToc();
        loadChapter(chapter.index, 0, true);
      });
      list.appendChild(btn);
      state.tocButtons.push(btn);
    });
  }

  function openToc() {
    closeSettings();
    closePos();
    $('tocPanel').hidden = false;
    updateNav();
  }

  function closeToc() { $('tocPanel').hidden = true; }

  function openSettings() {
    closeToc();
    closePos();
    syncSettingsUI();
    $('serverInput').value = serverUrl ? serverUrl.replace(/^https?:\/\//, '') : '';
    $('settingsPanel').hidden = false;
    syncPhoneStyle();
    syncPrefsFromServer();
  }

  function closeSettings() { $('settingsPanel').hidden = true; }

  function markLabel(mark) {
    if (!mark || mark.durChapterIndex == null) return '无记录';
    var title = mark.durChapterTitle || ('第 ' + (mark.durChapterIndex + 1) + ' 章');
    return (mark.durChapterPos ? '· 第 ' + (mark.durChapterPos + 1) + ' 字 ' : '') + title;
  }

  function renderPos() {
    $('posPhoneTitle').textContent = markLabel(state.marks.phone);
    $('posWebTitle').textContent = markLabel(state.marks.web);
    $('posPhone').disabled = !state.marks.phone;
    $('posWeb').disabled = !state.marks.web;
  }

  async function openPos() {
    closeToc();
    closeSettings();
    if (state.book) {
      try {
        var data = await api('/api/marks?bookUrl=' + encodeURIComponent(state.book.bookUrl));
        state.marks = (data && data.marks) || { phone: null, web: null };
      } catch (e) { /* 保留上次显示 */ }
    }
    updateRightDock();
    renderPos();
    $('posPanel').hidden = false;
  }

  function closePos() { $('posPanel').hidden = true; }

  function jumpToMark(mark) {
    if (!mark || !state.book) return;
    var target = null;
    for (var i = 0; i < state.chapters.length; i++) {
      if (state.chapters[i].index === mark.durChapterIndex) { target = state.chapters[i]; break; }
    }
    if (!target) return;
    closePos();
    loadChapter(target.index, mark.durChapterPos || 0, false, true);
  }

  // ---------- 打开书与章节渲染 ----------

  async function openBook(book, startOverride) {
    try {
      var toc = await api('/api/toc?bookUrl=' + encodeURIComponent(book.bookUrl));
      flushProgress();
      resetAloudState();
      clearChromeHideTimer();
      state.chromeVisible = false;
      state.aloudBarVisible = false;
      applyChromeReveal();
      state.marks = { phone: null, web: null };
      state.syncGuardUntil = 0;
      state.book = { bookUrl: book.bookUrl, name: toc.name || book.name, author: toc.author || book.author };
      state.chapters = toc.chapters || [];
      state.currentIndex = null;
      state.chapterTitle = '';
      state.paragraphs = [];
      state.pageStarts = null;
      $('crumb').textContent = '/ ' + (state.book.name || '');
      renderBooks();
      if (document.body.classList.contains('focus-mode')) {
        $('sidebar').classList.remove('reveal');
        $('pager').classList.remove('reveal');
      }
      renderToc();
      var startIndex = (startOverride && typeof startOverride.index === 'number' && !isNaN(startOverride.index))
        ? startOverride.index : toc.durChapterIndex;
      var startPos = (startOverride && typeof startOverride.pos === 'number' && !isNaN(startOverride.pos))
        ? startOverride.pos : (toc.durChapterPos || 0);
      var target = null;
      for (var i = 0; i < state.chapters.length; i++) {
        if (state.chapters[i].index === startIndex) { target = state.chapters[i]; break; }
      }
      if (!target) target = state.chapters[0];
      if (!target) {
        showReader();
        $('chapterTitle').textContent = '';
        $('chapterBody').replaceChildren();
        $('navInfo').textContent = '';
        $('chapterInfoTitle').textContent = '';
        toast('目录为空');
        return;
      }
      refreshMarks();
      await loadChapter(target.index, startPos, true, true);
    } catch (e) {
      if (!e.unauthorized) toast(e.message);
    }
  }

  function showReader() {
    state.view = 'reader';
    var focusBtn = $('btnFocus');
    if (focusBtn) {
      focusBtn.hidden = false;
      focusBtn.textContent = prefs.focusMode ? '退出专注' : '专注';
    }
    if (prefs.focusMode) {
      document.body.classList.add('focus-mode');
      $('sidebar').classList.remove('reveal');
      state.chromeVisible = false;
      applyChromeReveal();
    }
    $('readerEmpty').hidden = true;
    $('readerView').hidden = false;
    $('chapterInfo').hidden = false;
    $('pager').hidden = false;
    measureLayout();
    updatePagerButtons();
    updateRightDock();
  }

  function renderChapter(title, content) {
    // 与手机端 TextChapter 偏移体系对齐：标题每个非空行占「行文本长度 + 1（换行）」，
    // 正文每段占「段长 + 1（段尾换行）」；两端一致后朗读 chapterStart 与 durChapterPos 可直接对齐
    var titleOffset = title.split('\n').reduce(function (sum, s) {
      var t = s.trim();
      return sum + (t.length ? t.length + 1 : 0);
    }, 0);
    $('chapterTitle').textContent = title;
    var body = $('chapterBody');
    var frag = document.createDocumentFragment();
    var paragraphs = [];
    var offset = titleOffset;
    var paraNum = 0;
    var lines = content.split('\n');
    for (var i = 0; i < lines.length; i++) {
      var line = lines[i].replace(/\r$/, '');
      var p = document.createElement('p');
      if (!line.length) p.className = 'blank';
      else p.textContent = line;
      p.dataset.start = String(offset);
      p.dataset.len = String(line.length);
      frag.appendChild(p);
      paragraphs.push({ el: p, start: offset, len: line.length, num: line.length ? ++paraNum : 0 });
      offset += line.length + 1;
    }
    body.replaceChildren(frag);
    state.paragraphs = paragraphs;
    state.paraCount = paraNum;
    state.pageStarts = null;
  }

  // 可见区顶部（顶栏下缘）第一段即当前阅读位置：翻页、同步、恢复都以页首段为锚点
  function refOffset() {
    return window.scrollY + layout.top + 1;
  }

  function currentParagraph() {
    var paragraphs = state.paragraphs;
    if (!paragraphs.length) return null;
    var refY = refOffset();
    var chosen = paragraphs[0];
    var idx = 0;
    for (var i = 0; i < paragraphs.length; i++) {
      var rect = paragraphs[i].el.getBoundingClientRect();
      var top = rect.top + window.scrollY;
      if (top <= refY) { chosen = paragraphs[i]; idx = i; }
      else break;
    }
    return { start: chosen.start, index: idx, num: chosen.num, total: state.paraCount || paragraphs.length };
  }

  function currentCharPos() {
    var p = currentParagraph();
    return p ? p.start : 0;
  }

  function restoreScroll(pos) {
    var paragraphs = state.paragraphs;
    if (!paragraphs.length) return;
    var chosen = paragraphs[0];
    for (var i = 0; i < paragraphs.length; i++) {
      if (paragraphs[i].start <= pos) chosen = paragraphs[i];
      else break;
    }
    var rect = chosen.el.getBoundingClientRect();
    var topAbs = rect.top + window.scrollY;
    var y = Math.max(0, topAbs - layout.top);
    jumpScrollTo(y);
  }

  function jumpScrollTo(y) {
    state.suppressScroll = true;
    window.scrollTo(0, y);
    requestAnimationFrame(function () {
      requestAnimationFrame(function () { state.suppressScroll = false; });
    });
  }

  function chapterListIndex(index) {
    for (var i = 0; i < state.chapters.length; i++) {
      if (state.chapters[i].index === index) return i;
    }
    return -1;
  }

  function upNavInfo() {
    var idx = chapterListIndex(state.currentIndex);
    var para = currentParagraph();
    var starts = pageStarts();
    var page = currentPage();
    var info = idx >= 0 ? (idx + 1) + ' / ' + state.chapters.length : '';
    if (starts.length) info += ' · 第 ' + (page + 1) + '/' + starts.length + ' 页';
    if (para && para.num > 0) info += ' · ' + para.num + '/' + para.total + ' 段';
    $('navInfo').textContent = info;
    return idx;
  }

  function updatePagerButtons() {
    var idx = chapterListIndex(state.currentIndex);
    var starts = pageStarts();
    var page = currentPage();
    var hasPrev = idx > 0 || page > 0;
    var hasNext = idx >= 0 && (idx < state.chapters.length - 1 ||
      (starts.length > 0 && page < starts.length - 1));
    $('btnPrevPage').disabled = !hasPrev;
    $('btnNextPage').disabled = !hasNext;
    $('btnPrevChapter').disabled = idx <= 0;
    $('btnNextChapter').disabled = idx < 0 || idx >= state.chapters.length - 1;
  }

  function updateNav() {
    var idx = upNavInfo();
    updatePagerButtons();
    var title = state.chapterTitle || (state.book && state.book.name) || '';
    $('topTitle').textContent = title;
    $('chapterInfoTitle').textContent = title;
    for (var j = 0; j < state.tocButtons.length; j++) {
      state.tocButtons[j].classList.toggle('active', j === idx);
    }
    if (idx >= 0 && state.tocButtons[idx] && !$('tocPanel').hidden) {
      state.tocButtons[idx].scrollIntoView({ block: 'center' });
    }
    updateRightDock();
  }

  async function loadChapter(index, pos, saveAfter, fromSync, toLastPage, fromAloud) {
    if (!state.book) return false;
    var seq = ++state.loadSeq;
    if (!fromAloud) detachAloudIfNeeded();
    clearAloudHighlight();
    clearTimeout(state.saveTimer);
    state.saveTimer = 0;
    if (!fromAloud) flushProgress(false, fromSync);
    state.currentIndex = null;
    state.chapterTitle = '';
    state.paragraphs = [];
    state.paraCount = 0;
    state.pageStarts = null;
    $('chapterTitle').textContent = '加载中…';
    $('chapterBody').replaceChildren();
    updateNav();
    try {
      var data = await api('/api/content?bookUrl=' + encodeURIComponent(state.book.bookUrl) + '&index=' + index);
      if (seq !== state.loadSeq) return false;
      state.currentIndex = data.index;
      state.chapterTitle = data.title || '';
      renderChapter(state.chapterTitle, data.content || '');
      showReader();
      updateNav();
      jumpScrollTo(0);
      if (pos > 0 || toLastPage) {
        await new Promise(function (resolve) {
          requestAnimationFrame(function () { requestAnimationFrame(resolve); });
        });
        if (seq !== state.loadSeq) return false;
        if (pos > 0) {
          restoreScroll(pos);
        } else {
          var lastPage = Math.max(0, pageStarts().length - 1);
          if (lastPage > 0) gotoPage(lastPage);
        }
        updateNav();
      }
      if (saveAfter) scheduleSave(0, fromSync);
      if (!fromAloud) scheduleAloudFollowCheck();
      return true;
    } catch (e) {
      if (seq !== state.loadSeq) return false;
      if (e.unauthorized) return false;
      state.currentIndex = null;
      state.paragraphs = [];
      $('chapterTitle').textContent = '';
      updateNav();
      toast(e.message);
      return false;
    }
  }

  function stepChapter(delta) {
    var idx = chapterListIndex(state.currentIndex);
    if (idx < 0) return;
    var next = idx + delta;
    if (next < 0 || next >= state.chapters.length) return;
    loadChapter(state.chapters[next].index, 0, true, false, false, false)
      .then(function () { scheduleAloudFollowCheck(); });
  }

  // ---------- 进度同步 ----------

  function scheduleSave(delay, fromSync) {
    clearTimeout(state.saveTimer);
    state.saveTimer = setTimeout(function () {
      state.saveTimer = 0;
      flushProgress(false, fromSync);
    }, delay == null ? 1200 : delay);
  }

  function updateLocalBookProgress(payload) {
    for (var i = 0; i < state.books.length; i++) {
      if (state.books[i].bookUrl === payload.bookUrl) {
        state.books[i].durChapterIndex = payload.durChapterIndex;
        state.books[i].durChapterPos = payload.durChapterPos;
        state.books[i].durChapterTitle = payload.durChapterTitle;
        break;
      }
    }
    renderBooks();
  }

  // 服务器按「读得更多」合并后返回生效进度；若手机更靠前，电脑对齐到手机位置
  function applyServerProgress(progress) {
    if (state.aloudActive || Date.now() < state.syncGuardUntil) return;
    if (!progress || !state.book || state.view !== 'reader') return;
    if (progress.bookUrl !== state.book.bookUrl || state.currentIndex == null) return;
    var remoteIndex = progress.durChapterIndex;
    var remotePos = progress.durChapterPos || 0;
    if (!isAhead(remoteIndex, remotePos, state.currentIndex, currentCharPos())) return;
    var target = null;
    for (var i = 0; i < state.chapters.length; i++) {
      if (state.chapters[i].index === remoteIndex) { target = state.chapters[i]; break; }
    }
    if (!target) return;
    updateLocalBookProgress({
      bookUrl: state.book.bookUrl,
      durChapterIndex: remoteIndex,
      durChapterPos: remotePos,
      durChapterTitle: progress.durChapterTitle
    });
    if (remoteIndex === state.currentIndex) {
      restoreScroll(remotePos);
    } else {
      loadChapter(target.index, remotePos, false, true);
    }
  }

  function flushProgress(useBeacon, fromSync) {
    clearTimeout(state.saveTimer);
    state.saveTimer = 0;
    // 主窗口已锁定到置顶窗口：停止回写，由置顶窗口维护进度
    if (state.pinned) return;
    // 手动同步进行中不把旧网页位置回写服务端，避免触发手机端跟随旧位置
    if (state.syncing) return;
    if (!state.book || state.currentIndex == null || !serverUrl) return;
    var duringAloud = state.aloudActive;
    // 跟随朗读时进度由手机朗读维护，网页不回写/不覆盖
    if (duringAloud && state.aloudFollow) return;
    var payload = {
      bookUrl: state.book.bookUrl,
      durChapterIndex: state.currentIndex,
      durChapterPos: currentCharPos(),
      durChapterTitle: state.chapterTitle,
      fromSync: !!fromSync
    };
    // 脱离跟随手动翻阅时只记电脑端位置，不合并改写手机进度
    if (duringAloud) payload.markOnly = true;
    else updateLocalBookProgress(payload);
    var body = JSON.stringify(payload);
    var headers = { 'Content-Type': 'application/json' };
    if (token) headers['Authorization'] = 'Bearer ' + token;
    if (useBeacon) {
      // sendBeacon 不能带自定义头，用 keepalive fetch 携带 token
      try {
        fetch(serverUrl + '/api/progress', {
          method: 'POST',
          keepalive: true,
          headers: headers,
          body: body
        }).catch(function () {});
      } catch (e) {}
      return;
    }
    api('/api/progress', { method: 'POST', body: body })
      .then(function (data) {
        if (!duringAloud && data && data.progress) applyServerProgress(data.progress);
      })
      .catch(function () {});
  }

  // ---------- 翻页 ----------

  function measureLayout() {
    var bar = $('appbar');
    var info = $('chapterInfo');
    var pager = $('pager');
    var focus = document.body.classList.contains('focus-mode');
    var pagerH = 56;
    if (pager && !pager.hidden) {
      // 翻页条 min-height 依赖 --pager-h，测量时先清零避免朗读行收起后高度被旧值锁住
      pager.style.minHeight = '0px';
      pagerH = pager.offsetHeight || 56;
      pager.style.minHeight = '';
    }
    var infoH = (info && !info.hidden && info.offsetHeight) || 0;
    layout.top = (focus ? 0 : ((bar && bar.offsetHeight) || 56)) + infoH;
    layout.pager = pagerH;
    // 翻页条实测高度写入 --pager-h（专注模式下翻页条常驻，同样按实测高度）
    document.documentElement.style.setProperty('--pager-h', pagerH + 'px');
    state.pageStarts = null;
  }

  // 专注模式下顶栏默认隐藏，点击正文/空白切换显示
  function applyChromeReveal() {
    var focus = document.body.classList.contains('focus-mode');
    var show = focus && state.chromeVisible;
    $('appbar').classList.toggle('reveal', show);
    document.body.classList.toggle('focus-chrome', show);
  }

  function focusChromeShown() {
    return !!state.chromeVisible;
  }

  function clearChromeHideTimer() {
    if (state.chromeHideTimer) {
      clearTimeout(state.chromeHideTimer);
      state.chromeHideTimer = 0;
    }
  }

  // 专注模式：点击唤出的顶栏/朗读控制条/侧栏/翻页条，5 秒无点击自动消失；滚动与鼠标移动不触发也不续时
  function hideFocusChrome() {
    clearChromeHideTimer();
    state.chromeVisible = false;
    state.aloudBarVisible = false;
    applyChromeReveal();
    $('sidebar').classList.remove('reveal');
    updateAloudBar();
  }

  function scheduleChromeAutoHide() {
    clearChromeHideTimer();
    if (!document.body.classList.contains('focus-mode') || !focusChromeShown()) return;
    state.chromeHideTimer = setTimeout(function () {
      state.chromeHideTimer = 0;
      if (!document.body.classList.contains('focus-mode') || !focusChromeShown()) return;
      hideFocusChrome();
    }, CHROME_IDLE_MS);
  }

  // 专注阅读：收起侧栏、顶栏与底部翻页条，只留正文；点击唤出顶栏/朗读控制条，5 秒无点击自动消失
  function setFocusMode(on) {
    var anchor = state.view === 'reader' && state.currentIndex != null ? currentCharPos() : null;
    document.body.classList.toggle('focus-mode', !!on);
    var btn = $('btnFocus');
    if (btn) btn.textContent = on ? '退出专注' : '专注';
    clearChromeHideTimer();
    $('sidebar').classList.remove('reveal');
    state.chromeVisible = false;
    state.aloudBarVisible = false;
    $('appbar').classList.remove('reveal');
    document.body.classList.remove('focus-chrome');
    $('pager').classList.remove('reveal');
    prefs.focusMode = !!on;
    prefsHasLocal = true;
    prefsDirty = true;
    savePrefs();
    schedulePushPrefs();
    measureLayout();
    updateRightDock();
    setTimeout(function () {
      measureLayout();
      updateRightDock();
      if (anchor != null && state.view === 'reader' && state.currentIndex != null) {
        restoreScroll(anchor);
        updateNav();
        scheduleAloudFollowCheck();
      }
    }, 220);
  }

  function lineHeightPx() {
    var paragraphs = state.paragraphs;
    for (var i = 0; i < paragraphs.length; i++) {
      if (paragraphs[i].len > 0) {
        var lh = parseFloat(getComputedStyle(paragraphs[i].el).lineHeight);
        if (lh > 0) return lh;
      }
    }
    return 0;
  }

  // 把可见起点吸附到行顶（向下取整）：首行完整显示，且与前页只重叠不漏行
  function snapToLine(docY) {
    var paragraphs = state.paragraphs;
    var lh = lineHeightPx();
    if (!paragraphs.length || !lh) return docY;
    for (var i = 0; i < paragraphs.length; i++) {
      var rect = paragraphs[i].el.getBoundingClientRect();
      var top = rect.top + window.scrollY;
      var h = rect.height;
      if (h <= 0) continue;
      if (docY < top) return Math.max(0, top);
      if (docY <= top + h) {
        var snapped = top + Math.floor((docY - top) / lh + 1e-4) * lh;
        if (snapped > top + h - 1) snapped = top + h;
        return Math.max(0, snapped);
      }
    }
    return docY;
  }

  function scrollToDoc(docY) {
    var target = docY <= layout.top ? layout.top : snapToLine(docY);
    var y = Math.max(0, target - layout.top);
    var max = Math.max(0, document.documentElement.scrollHeight - window.innerHeight);
    jumpScrollTo(Math.min(y, max));
  }

  // 一页的可用高度：视口扣掉顶栏与底部翻页条
  function pageStep() {
    return Math.max(200, window.innerHeight - layout.top - layout.pager);
  }

  // 按整行切页：每页首行完整、页间不重不漏；返回每页首行的文档坐标（递增）
  // 首页需给章节标题留出高度，避免标题顶掉正文末行
  function pageStarts() {
    if (state.pageStarts) return state.pageStarts;
    var starts = [];
    var lh = lineHeightPx();
    if (!lh || !state.paragraphs.length) {
      state.pageStarts = starts;
      return starts;
    }
    var viewH = pageStep();
    var rows = [];
    for (var i = 0; i < state.paragraphs.length; i++) {
      var rect = state.paragraphs[i].el.getBoundingClientRect();
      var h = rect.height;
      if (h <= 0) continue;
      var top = rect.top + window.scrollY;
      var count = Math.max(1, Math.round(h / lh));
      for (var k = 0; k < count; k++) rows.push(top + k * lh);
    }
    var i = 0;
    var first = true;
    while (i < rows.length) {
      starts.push(rows[i]);
      var capacity = viewH;
      if (first) {
        var titleHeight = Math.max(0, rows[i] - layout.top);
        capacity = Math.max(lh, viewH - titleHeight);
        first = false;
      }
      var limit = rows[i] + capacity;
      var j = i + 1;
      while (j < rows.length && rows[j] + lh <= limit + 0.5) j++;
      if (j <= i) j = i + 1;
      i = j;
    }
    state.pageStarts = starts;
    adjustEndSpacer(starts);
    return starts;
  }

  // 末尾补足空白高度，让最后一页也能整页对齐滚动（与手机末页对齐一致）
  function adjustEndSpacer(starts) {
    var spacer = $('endSpacer');
    if (!spacer) return;
    spacer.style.height = '0px';
    if (starts.length <= 1) return;
    var natural = document.documentElement.scrollHeight;
    var desired = starts[starts.length - 1] - layout.top + window.innerHeight;
    var needed = Math.max(0, desired - natural);
    spacer.style.height = needed + 'px';
  }

  function pageIndexAtDocY(docY) {
    var starts = pageStarts();
    if (!starts.length) return 0;
    var idx = 0;
    for (var i = 0; i < starts.length; i++) {
      if (starts[i] <= docY + 1) idx = i;
      else break;
    }
    return idx;
  }

  function paragraphAtPos(pos) {
    var paragraphs = state.paragraphs;
    if (!paragraphs.length) return null;
    var chosen = paragraphs[0];
    for (var i = 0; i < paragraphs.length; i++) {
      if (paragraphs[i].start <= pos) chosen = paragraphs[i];
      else break;
    }
    return chosen;
  }

  // 字符偏移对应的文档纵坐标：用 Range 取该字符所在行的真实位置，按段落逐行对齐
  function charDocY(pos) {
    var p = paragraphAtPos(pos);
    if (!p) return 0;
    var top = p.el.getBoundingClientRect().top + window.scrollY;
    if (p.len <= 0 || !p.el.firstChild) return top;
    var offset = Math.max(0, Math.min(p.len - 1, pos - p.start));
    try {
      var range = document.createRange();
      range.setStart(p.el.firstChild, offset);
      range.setEnd(p.el.firstChild, Math.min(p.len, offset + 1));
      var rect = range.getBoundingClientRect();
      if (rect && (rect.height > 0 || rect.top > 0 || rect.left > 0)) {
        return rect.top + window.scrollY;
      }
    } catch (e) { /* 回退到段落首行 */ }
    return top;
  }

  function pageIndexForCharPos(pos) {
    return pageIndexAtDocY(charDocY(pos));
  }

  // 朗读位置所在页：长段落跨页时两端都以段首为锚点，若朗读位置落在当前页锚点所在段落且页号更靠前，
  // 视为仍在当前页（避免停在同段内被拉回上一页；朗读位置更靠后时照常跟随翻页）
  function aloudPageForCharPos(pos) {
    var page = pageIndexForCharPos(pos);
    var cur = currentPage();
    if (page >= cur) return page;
    var a = paragraphAtPos(pos);
    var b = paragraphAtPos(currentCharPos());
    return (a && b && a === b) ? cur : page;
  }

  function currentPage() {
    return pageIndexAtDocY(window.scrollY + layout.top);
  }

  function gotoPage(page) {
    var starts = pageStarts();
    if (!starts.length) return;
    // 第一页回到顶部，连带显示章节标题
    if (page <= 0) {
      scrollToDoc(0);
      return;
    }
    var idx = Math.max(0, Math.min(starts.length - 1, page));
    scrollToDoc(starts[idx]);
  }

  function turnPage(delta, manual) {
    if (!state.book || state.currentIndex == null) return Promise.resolve(false);
    if (manual) detachAloudIfNeeded();
    var page = currentPage();
    var count = pageStarts().length;
    var idx = chapterListIndex(state.currentIndex);
    if (delta > 0) {
      if (page < count - 1) {
        gotoPage(page + 1);
      } else if (idx >= 0 && idx < state.chapters.length - 1) {
        return loadChapter(state.chapters[idx + 1].index, 0, true, false, false, false)
          .then(function () { if (manual) scheduleAloudFollowCheck(); });
      } else {
        if (manual) updateNav();
        return Promise.resolve(false);
      }
    } else if (delta < 0) {
      if (page > 0) {
        gotoPage(page - 1);
      } else if (idx > 0) {
        return loadChapter(state.chapters[idx - 1].index, 0, true, false, true, false)
          .then(function () { if (manual) scheduleAloudFollowCheck(); });
      } else {
        if (manual) updateNav();
        return Promise.resolve(false);
      }
    } else {
      return Promise.resolve(false);
    }
    if (manual) {
      updateNav();
      scheduleSave(1200);
      scheduleAloudFollowCheck();
    }
    return Promise.resolve(true);
  }

  // ---------- 朗读高亮 ----------

  function resetAloudState() {
    state.aloudActive = false;
    state.aloudFollow = true;
    state.aloud = null;
    state.aloudPage = -1;
    state.aloudBarVisible = false;
    state.aloudLoadAt = 0;
    clearTimeout(aloudCheckTimer);
    aloudCheckTimer = 0;
    clearAloudHighlight();
  }

  function clearAloudHighlight() {
    if (state.aloudEl) {
      state.aloudEl.classList.remove('aloud-active');
      state.aloudEl = null;
    }
    state.aloudPage = -1;
  }

  // 手动翻页/切章/滚动即脱离跟随：朗读继续原位置，等读到用户停留的页再恢复跟随
  function detachAloudIfNeeded() {
    if (state.aloudActive && state.aloudFollow) {
      state.aloudFollow = false;
      state.aloudPage = -1;
      updateAloudBar();
      updateRightDock();
    }
  }

  function scheduleAloudFollowCheck() {
    clearTimeout(aloudCheckTimer);
    aloudCheckTimer = setTimeout(function () {
      aloudCheckTimer = 0;
      restoreAloudFollowOnVisiblePage();
    }, 0);
  }

  function restoreAloudFollowOnVisiblePage() {
    if (!state.aloudActive || state.aloudFollow) return false;
    var aloud = state.aloud;
    if (!aloud || !state.book || aloud.bookUrl !== state.book.bookUrl) return false;
    if (aloud.chapterIndex !== state.currentIndex) return false;
    var speakingPage = aloudPageForCharPos(aloud.chapterStart || 0);
    if (speakingPage !== currentPage()) return false;
    state.aloudFollow = true;
    state.aloudPage = speakingPage;
    highlightAloudParagraph(aloud.chapterStart || 0);
    updateAloudBar();
    updateRightDock();
    return true;
  }

  function highlightAloudParagraph(pos) {
    var paragraphs = state.paragraphs;
    var chosen = null;
    for (var i = 0; i < paragraphs.length; i++) {
      if (paragraphs[i].start <= pos && paragraphs[i].len > 0) chosen = paragraphs[i];
      else if (paragraphs[i].start > pos) break;
    }
    if (!chosen) {
      for (var j = 0; j < paragraphs.length; j++) {
        if (paragraphs[j].len > 0) { chosen = paragraphs[j]; break; }
      }
    }
    var el = chosen ? chosen.el : null;
    if (state.aloudEl === el) return el;
    if (state.aloudEl) state.aloudEl.classList.remove('aloud-active');
    state.aloudEl = el;
    if (el) el.classList.add('aloud-active');
    return el;
  }

  // 朗读控制后的短暂乐观状态：避免 400ms 轮询在手机端事件到达前把按钮/控制条闪回旧值
  function applyAloudGuard(data) {
    var guard = state.aloudGuard;
    if (!guard) return data;
    if (Date.now() > guard.until) {
      state.aloudGuard = null;
      return data;
    }
    if (!data || !data.active) return data;
    if (guard.stop) return { active: false };
    if (typeof guard.playing === 'boolean') {
      return Object.assign({}, data, { playing: guard.playing });
    }
    return data;
  }

  // 听书控制条：并入底部翻页条，与翻页按钮同一行；手机朗读中（含朗读别的书）常驻显示，停止/离开阅读视图后收起
  // 按钮：本页开始 / 原进度（脱离跟随时显示）/ 暂停|继续；上一章、下一章只翻页，不控制朗读
  function updateAloudBar() {
    var bar = $('aloudBar');
    if (!bar) return;
    var aloud = state.aloudGlobal;
    var show = !!(aloud && aloud.active && state.view === 'reader');
    if (!show) {
      if (!bar.hidden) {
        bar.hidden = true;
        measureLayout();
        if (state.view === 'reader' && state.currentIndex != null) {
          updateNav();
          updateRightDock();
        }
      }
      return;
    }
    if (bar.hidden) {
      bar.hidden = false;
      measureLayout();
      if (state.view === 'reader' && state.currentIndex != null) {
        updateNav();
        updateRightDock();
      }
    }
    var playing = !!aloud.playing;
    var toggle = $('aloudToggle');
    var toggleText = playing ? '暂停' : '继续';
    if (toggle && toggle.textContent !== toggleText) toggle.textContent = toggleText;
    var sameBook = !!(state.book && aloud.bookUrl === state.book.bookUrl);
    // 脱离跟随时与手机一致给出「本页开始」「原进度」（前者仅同书脱离时可用）
    var detached = !(sameBook && state.aloudActive && state.aloudFollow);
    var backBtn = $('aloudBack');
    if (backBtn) backBtn.hidden = !detached;
    var hereBtn = $('aloudHere');
    if (hereBtn) hereBtn.hidden = !(sameBook && state.aloudActive && !state.aloudFollow);
  }

  async function controlAloud(action) {
    if (!serverUrl || !token || state.aloudControlBusy) return;
    state.aloudControlBusy = true;
    try {
      await api('/api/aloud', { method: 'POST', body: JSON.stringify({ action: action }) });
      var aloud = state.aloudGlobal;
      var now = Date.now();
      if (action === 'stop') {
        state.aloudGuard = { stop: true, until: now + 1500 };
        state.aloudGlobal = null;
        if (state.aloudActive || state.aloud) resetAloudState();
      } else if (aloud && (action === 'pause' || action === 'resume' || action === 'toggle')) {
        var nextPlaying = action === 'pause' ? false : (action === 'resume' ? true : !aloud.playing);
        aloud.playing = nextPlaying;
        state.aloudGuard = { playing: nextPlaying, until: now + 1200 };
      }
      updateAloudBar();
      updateRightDock();
    } catch (e) {
      if (!e.unauthorized) toast(e.message || '控制失败');
    } finally {
      state.aloudControlBusy = false;
    }
  }

  // 回到听书的位置：跳到手机当前朗读章节/位置并恢复跟随（同手机「原进度」）
  async function backToAloudPosition() {
    var aloud = state.aloudGlobal;
    if (!aloud || !aloud.active) return;
    var targetIndex = aloud.chapterIndex;
    var targetPos = aloud.chapterStart || 0;
    try {
      if (!state.book || state.book.bookUrl !== aloud.bookUrl) {
        var targetBook = null;
        (state.books || []).forEach(function (book) {
          if (!targetBook && book.bookUrl === aloud.bookUrl) targetBook = book;
        });
        if (!targetBook) {
          toast('未找到正在朗读的书');
          return;
        }
        await openBook(targetBook, { index: targetIndex, pos: targetPos });
        state.aloudFollow = true;
        state.aloudPage = -1;
        updateAloudBar();
        updateRightDock();
        return;
      }
      if (state.currentIndex !== targetIndex) {
        await loadChapter(targetIndex, 0, false, true, false, true);
        if (!state.book || state.currentIndex !== targetIndex) return;
      }
      state.aloudFollow = true;
      state.aloudPage = pageIndexForCharPos(targetPos);
      gotoPage(state.aloudPage);
      highlightAloudParagraph(targetPos);
      updateNav();
      updateAloudBar();
      updateRightDock();
    } catch (e) {
      if (!e.unauthorized) toast(e.message || '回到听书位置失败');
    }
  }

  // 从本页开始：让手机从网页当前页首段重新开始朗读（同手机「从本页听」）
  async function readAloudFromHere() {
    if (!state.book || state.currentIndex == null || state.aloudStartBusy) return;
    state.aloudStartBusy = true;
    var pos = currentCharPos();
    var bookUrl = state.book.bookUrl;
    var chapterIndex = state.currentIndex;
    var hereBtn = $('aloudHere');
    if (hereBtn) hereBtn.disabled = true;
    try {
      var data = await api('/api/aloud', {
        method: 'POST',
        body: JSON.stringify({
          action: 'fromHere',
          bookUrl: bookUrl,
          chapterIndex: chapterIndex,
          chapterStart: pos
        })
      });
      // 服务端已把朗读位置更新到本页（chapterStart === pos）才立即应用；否则等轮询回报新位置再恢复跟随（避免旧位置把页面抢回去）
      if (data && data.active && data.bookUrl === bookUrl &&
          data.chapterIndex === chapterIndex && data.chapterStart === pos) {
        await applyAloud(data);
      }
      updateAloudBar();
      updateRightDock();
    } catch (e) {
      if (!e.unauthorized) toast(e.message || '从本页开始失败');
    } finally {
      state.aloudStartBusy = false;
      if (hereBtn) hereBtn.disabled = false;
    }
  }

  // 启动听书（底栏「听」）：让手机从网页当前页开始朗读（同手机阅读页点「朗读」），
  // 手机未打开本书时由服务端切书并启动，随后两端按朗读高亮同步
  async function startAloudHere() {
    if (!state.book || state.currentIndex == null || state.aloudStartBusy) return;
    if (!serverUrl || !token) return;
    state.aloudStartBusy = true;
    var pos = currentCharPos();
    var bookUrl = state.book.bookUrl;
    var chapterIndex = state.currentIndex;
    var btn = $('btnPagerListen');
    if (btn) btn.disabled = true;
    try {
      var data = await api('/api/aloud', {
        method: 'POST',
        body: JSON.stringify({
          action: 'start',
          bookUrl: bookUrl,
          chapterIndex: chapterIndex,
          chapterStart: pos
        })
      });
      // 响应已带新位置时立即切到朗读条（不等下一次轮询）；位置不符（服务未在 2s 内接手）则等轮询
      if (data && data.active && state.book && data.bookUrl === bookUrl &&
          data.chapterIndex === chapterIndex && data.chapterStart === pos) {
        await applyAloud(data);
      }
      updateAloudBar();
      updateRightDock();
    } catch (e) {
      if (!e.unauthorized) toast(e.message || '启动听书失败');
    } finally {
      state.aloudStartBusy = false;
      if (btn) btn.disabled = false;
    }
  }

  // 手机朗读高亮同步：跟随朗读时按页滚动；手动翻页脱离后不抢滚动，读到当前页再恢复跟随
  async function applyAloud(data) {
    var aloudWasActive = !!(state.aloudGlobal && state.aloudGlobal.active);
    data = applyAloudGuard(data);
    state.aloudGlobal = (data && data.active) ? data : null;
    if (!state.aloudGlobal || !aloudWasActive) state.aloudBarVisible = false;
    var active = !!(data && data.active && state.book && state.view === 'reader' &&
      data.bookUrl === state.book.bookUrl);
    if (!active) {
      if (state.aloudActive || state.aloud) resetAloudState();
      else clearAloudHighlight();
      updateAloudBar();
      updateRightDock();
      return;
    }
    if (!state.aloudActive) {
      state.aloudActive = true;
      state.aloudFollow = true;
      state.aloudPage = -1;
      state.aloudLoadAt = 0;
    }
    state.aloud = data;
    updateAloudBar();
    updateRightDock();
    // 跟随中允许 currentIndex 为空（跨章加载失败后 2s 重试）；脱离跟随时不自动加载
    if (state.currentIndex == null && !state.aloudFollow) return;
    if (data.chapterIndex !== state.currentIndex) {
      clearAloudHighlight();
      if (!state.aloudFollow || state.aloudLoading) return;
      if (state.aloudLoadAt && Date.now() - state.aloudLoadAt < 2000) return;
      var target = null;
      for (var i = 0; i < state.chapters.length; i++) {
        if (state.chapters[i].index === data.chapterIndex) { target = state.chapters[i]; break; }
      }
      if (!target) return;
      state.aloudLoading = true;
      state.aloudLoadAt = Date.now();
      try {
        await loadChapter(target.index, 0, false, true, false, true);
      } finally {
        state.aloudLoading = false;
      }
      if (state.currentIndex === target.index) {
        state.aloudLoadAt = 0;
      } else {
        return;
      }
      if (!state.aloudActive || !state.aloudFollow) return;
      var latest = state.aloud;
      if (!latest || latest.chapterIndex !== state.currentIndex) return;
      data = latest;
    }
    var el = highlightAloudParagraph(data.chapterStart || 0);
    if (!el) return;
    var speakingPage = aloudPageForCharPos(data.chapterStart || 0);
    if (!state.aloudFollow) {
      if (speakingPage === currentPage()) {
        state.aloudFollow = true;
        state.aloudPage = speakingPage;
        updateAloudBar();
        updateRightDock();
      }
      return;
    }
    if (speakingPage !== state.aloudPage || currentPage() !== speakingPage) {
      state.aloudPage = speakingPage;
      gotoPage(speakingPage);
      updateNav();
    }
  }

  // ---------- 底栏同步与上下章按钮 ----------

  function isAtPhoneMark(phone) {
    if (!phone || phone.durChapterIndex == null) return true;
    if (state.currentIndex == null) return true;
    if (phone.durChapterIndex !== state.currentIndex) return false;
    var phoneP = paragraphAtPos(phone.durChapterPos || 0);
    var webP = paragraphAtPos(currentCharPos());
    if (phoneP && webP) return phoneP === webP;
    return true;
  }

  function updateSyncBallTitle(phone) {
    var text = '同步手机进度';
    if (phone && phone.durChapterTitle) text += '：' + phone.durChapterTitle;
    var btn = $('btnPagerSync');
    if (btn) {
      btn.title = text;
      btn.setAttribute('aria-label', text);
    }
  }

  function scheduleRightDockUpdate() {
    clearTimeout(dockTimer);
    dockTimer = setTimeout(updateRightDock, 100);
  }

  // 所有功能按钮并入底部翻页条一行；同步仅在与手机进度不一致时显示；
  // 「听」仅在本书未在朗读时显示（手机读本书时由朗读条「本页开始/暂停」接管，读别的书时仍可切到本书）
  function updateRightDock() {
    var pagerSync = $('btnPagerSync');
    var pagerListen = $('btnPagerListen');
    if (state.view !== 'reader' || !state.book) {
      if (pagerSync) pagerSync.hidden = true;
      if (pagerListen) pagerListen.hidden = true;
      return;
    }
    var phone = state.marks && state.marks.phone;
    var followingAloud = state.aloudActive && state.aloudFollow;
    var aloud = state.aloudGlobal;
    var sameBook = !!(state.book && aloud && aloud.bookUrl === state.book.bookUrl);
    var canListen = !(state.aloudActive && sameBook);
    var needSync = !followingAloud && !!phone && !isAtPhoneMark(phone);
    if (pagerSync) pagerSync.hidden = !needSync;
    if (pagerListen) pagerListen.hidden = !canListen;
    updateSyncBallTitle(phone);
  }

  async function refreshMarks() {
    if (!state.book || !serverUrl || !token) return;
    var bookUrl = state.book.bookUrl;
    try {
      var data = await api('/api/marks?bookUrl=' + encodeURIComponent(bookUrl));
      if (!state.book || state.book.bookUrl !== bookUrl || !data || !data.marks) return;
      state.marks = {
        phone: data.marks.phone || null,
        web: data.marks.web || null
      };
      updateRightDock();
    } catch (e) { /* 忽略位置刷新失败 */ }
  }

  function postSyncedProgress(chapterIndex, pos, title) {
    if (!state.book) return;
    state.syncGuardUntil = Date.now() + 3000;
    var payload = {
      bookUrl: state.book.bookUrl,
      durChapterIndex: chapterIndex,
      durChapterPos: pos,
      durChapterTitle: title,
      fromSync: false,
      force: true
    };
    updateLocalBookProgress(payload);
    api('/api/progress', { method: 'POST', body: JSON.stringify(payload) })
      .then(function (data) {
        if (data && data.progress) {
          state.marks = state.marks || { phone: null, web: null };
          state.marks.web = {
            durChapterIndex: data.progress.durChapterIndex,
            durChapterPos: data.progress.durChapterPos,
            durChapterTitle: data.progress.durChapterTitle,
            durChapterTime: data.progress.durChapterTime
          };
          updateRightDock();
        }
      })
      .catch(function () {});
  }

  async function syncToPhoneMark() {
    if (!state.book || state.currentIndex == null) return;
    var syncButtons = [$('btnPagerSync')].filter(function (b) { return !!b; });
    syncButtons.forEach(function (b) { b.disabled = true; });
    try {
      var data = await api('/api/marks?bookUrl=' + encodeURIComponent(state.book.bookUrl));
      if (!state.book || !data) return;
      state.marks = {
        phone: (data.marks && data.marks.phone) || null,
        web: (data.marks && data.marks.web) || null
      };
      var phone = state.marks.phone;
      if (!phone) {
        toast('手机暂无阅读位置');
        updateRightDock();
        return;
      }
      if (isAtPhoneMark(phone)) {
        updateRightDock();
        return;
      }
      var targetIndex = phone.durChapterIndex;
      var targetPos = phone.durChapterPos || 0;
      var idx = chapterListIndex(targetIndex);
      if (idx < 0) {
        toast('未找到手机阅读的章节');
        updateRightDock();
        return;
      }
      var targetTitle = phone.durChapterTitle || state.chapters[idx].title || '';
      state.syncGuardUntil = Date.now() + 10000;
      state.syncing = true;
      detachAloudIfNeeded();
      if (targetIndex === state.currentIndex) {
        restoreScroll(targetPos);
        updateNav();
      } else {
        await loadChapter(targetIndex, targetPos, false, true, false, false);
        if (!state.book || state.currentIndex !== targetIndex) return;
      }
      postSyncedProgress(targetIndex, targetPos, targetTitle);
      updateRightDock();
      scheduleAloudFollowCheck();
    } catch (e) {
      if (!e.unauthorized) toast(e.message || '同步失败');
    } finally {
      state.syncing = false;
      syncButtons.forEach(function (b) { b.disabled = false; });
    }
  }

  // 定时轮询手机朗读高亮（400ms）、阅读进度与手机配色（约 6s）
  function pollProgress() {
    clearInterval(state.pollTimer);
    var ticks = 0;
    var styleTicks = 0;
    var prefsTicks = 0;
    state.pollTimer = setInterval(function () {
      // 手机换肤/切日夜模式后网页自动跟上，书架与阅读视图都刷新
      if (document.visibilityState === 'visible' && serverUrl && token && ++styleTicks % 15 === 0) {
        syncPhoneStyle();
      }
      // 网页端/插件端设置同步：约 2 秒拉一次
      if (document.visibilityState === 'visible' && serverUrl && token && ++prefsTicks % 5 === 0) {
        syncPrefsFromServer();
      }
      if (state.view !== 'reader' || !state.book) {
        if (state.aloudActive || state.aloud) resetAloudState();
        else clearAloudHighlight();
        state.aloudGlobal = null;
        updateAloudBar();
        return;
      }
      if (document.visibilityState !== 'visible' || !serverUrl || !token) return;
      api('/api/aloud')
        .then(function (data) { return applyAloud(data); })
        .catch(function () {});
      if (++ticks % 15 === 0 && state.currentIndex != null) {
        api('/api/progress?bookUrl=' + encodeURIComponent(state.book.bookUrl))
          .then(function (data) {
            if (data && data.progress) applyServerProgress(data.progress);
          })
          .catch(function () {});
        refreshMarks();
      }
    }, 400);
  }

  // ---------- 事件 ----------

  function stepPref(key, sign) {
    var delta = key === 'fontSize' ? 1 : (key === 'lineHeight' ? 0.1 : 20);
    var min = key === 'fontSize' ? 14 : (key === 'lineHeight' ? 1.4 : 560);
    var max = key === 'fontSize' ? 32 : (key === 'lineHeight' ? 2.8 : 1100);
    var value = clampNumber(prefs[key] + delta * sign, min, max, DEFAULT_PREFS[key]);
    value = key === 'lineHeight' ? Math.round(value * 100) / 100 : Math.round(value);
    updatePrefs(function () { prefs[key] = value; });
  }

  // ---------- 锁定到屏幕：独立置顶窗口（Document Picture-in-Picture）承载阅读页 ----------

  function saveProgressNow() {
    if (!state.book || state.currentIndex == null || !serverUrl || !token) return Promise.resolve();
    var payload = {
      bookUrl: state.book.bookUrl,
      durChapterIndex: state.currentIndex,
      durChapterPos: currentCharPos(),
      durChapterTitle: state.chapterTitle,
      fromSync: false
    };
    updateLocalBookProgress(payload);
    return api('/api/progress', { method: 'POST', body: JSON.stringify(payload) }).catch(function () {});
  }

  function showPinOverlay(on) {
    var ov = $('pinOverlay');
    if (ov) ov.hidden = !on;
  }

  function reloadMainAfterPin() {
    // 记住当前书，主窗口重载后自动回到该书最新进度
    try {
      if (state.book) localStorage.setItem('readerweb_resume_after_pin', state.book.bookUrl);
    } catch (e) {}
    setTimeout(function () { location.reload(); }, 200);
  }

  function exitPin() {
    var win = state.pipWindow;
    state.pipWindow = null;
    // 保持 pinned 拦截主窗口卸载时的旧进度回写，等置顶窗口保存进度后再重载
    state.pinned = true;
    showPinOverlay(false);
    try { if (win && !win.closed) win.close(); } catch (e) {}
    reloadMainAfterPin();
  }

  async function lockToScreen() {
    if (state.pinned) { exitPin(); return; }
    if (!state.book || state.currentIndex == null) { toast('请先打开一本书'); return; }
    if (!window.documentPictureInPicture) {
      toast('当前浏览器不支持置顶窗口，请使用新版 Chrome/Edge');
      return;
    }
    var btn = $('btnPin');
    if (btn) btn.disabled = true;
    var pipWindow = null;
    try {
      var w = Math.min(760, Math.max(420, window.innerWidth));
      var h = Math.min(900, Math.max(480, window.innerHeight));
      pipWindow = await window.documentPictureInPicture.requestWindow({ width: w, height: h });
      state.pinned = true;
      state.pipWindow = pipWindow;
      clearInterval(state.pollTimer);
      state.pollTimer = 0;
      clearTimeout(state.saveTimer);
      state.saveTimer = 0;
      showPinOverlay(true);
      var pos = currentCharPos();
      var bookUrl = state.book.bookUrl;
      var index = state.currentIndex;
      await saveProgressNow();
      var base = (typeof chrome !== 'undefined' && chrome.runtime && chrome.runtime.getURL)
        ? chrome.runtime.getURL('reader.html') : 'reader.html';
      var src = base + '?pip=1&bookUrl=' + encodeURIComponent(bookUrl) +
        '&index=' + encodeURIComponent(index) + '&pos=' + encodeURIComponent(pos);
      var frame = pipWindow.document.createElement('iframe');
      frame.src = src;
      frame.style.cssText = 'position:fixed;inset:0;width:100%;height:100%;border:0;background:#000';
      pipWindow.document.body.style.margin = '0';
      pipWindow.document.body.style.overflow = 'hidden';
      pipWindow.document.body.appendChild(frame);
      pipWindow.addEventListener('pagehide', function () {
        if (state.pipWindow !== pipWindow) return;
        state.pipWindow = null;
        // 保持 pinned 拦截主窗口卸载时的旧进度回写；等置顶窗口 keepalive 保存进度后重载
        showPinOverlay(false);
        reloadMainAfterPin();
      });
    } catch (e) {
      if (pipWindow) { try { pipWindow.close(); } catch (err) {} }
      state.pinned = false;
      state.pipWindow = null;
      showPinOverlay(false);
      toast((e && e.message) || '无法锁定到屏幕');
    } finally {
      if (btn) btn.disabled = false;
    }
  }

  function bindEvents() {
    $('loginForm').addEventListener('submit', doLogin);
    $('loginSettings').addEventListener('click', function () {
      hideLogin();
      openSettings();
    });
    $('btnReconnect').addEventListener('click', function () {
      showLogin('');
    });
    $('serverLabel').addEventListener('click', function () {
      if (!serverUrl || !token) showLogin('');
    });

    $('btnSidebar').addEventListener('click', function () {
      var anchor = state.view === 'reader' && state.currentIndex != null ? currentCharPos() : null;
      document.body.classList.toggle('sidebar-collapsed');
      setTimeout(function () {
        measureLayout();
        updateRightDock();
        if (anchor != null && state.view === 'reader' && state.currentIndex != null) {
          restoreScroll(anchor);
          updateNav();
          scheduleAloudFollowCheck();
        }
      }, 220);
    });

    $('btnFocus').addEventListener('click', function () {
      setFocusMode(!document.body.classList.contains('focus-mode'));
    });

    document.addEventListener('mousemove', function (e) {
      if (!document.body.classList.contains('focus-mode')) return;
      var side = $('sidebar');
      // 专注模式只在点击唤出的窗口期内响应边缘唤出；隐藏后鼠标移动不触发
      if (!state.chromeVisible) {
        side.classList.remove('reveal');
        return;
      }
      var sideOpen = side.classList.contains('reveal');
      side.classList.toggle('reveal', e.clientX < 20 || (sideOpen && e.clientX <= side.offsetWidth));
    });

    $('bookFilter').addEventListener('input', function () {
      state.filter = this.value.trim().toLowerCase();
      renderBooks();
    });

    $('serverSave').addEventListener('click', async function () {
      var s = normalizeServer($('serverInput').value);
      if (!s) {
        toast('请输入手机地址，例如 192.168.1.5:11222');
        return;
      }
      serverUrl = s;
      await storageSet({ readerweb_server: serverUrl });
      $('serverInput').value = serverUrl.replace(/^https?:\/\//, '');
      setConn(false);
      if (!token) {
        showLogin('');
        return;
      }
      await loadBooks();
      if ($('loginOverlay').hidden) toast('已切换到 ' + serverUrl.replace(/^https?:\/\//, ''));
    });

    $('btnPrevChapter').addEventListener('click', function () { stepChapter(-1); });
    $('btnNextChapter').addEventListener('click', function () { stepChapter(1); });
    $('btnPagerSync').addEventListener('click', function () { syncToPhoneMark(); });
    $('btnPin').addEventListener('click', function () { lockToScreen(); });
    $('btnUnpin').addEventListener('click', function () { exitPin(); });
    $('aloudBack').addEventListener('click', function () { backToAloudPosition(); });
    $('aloudHere').addEventListener('click', function () { readAloudFromHere(); });
    $('aloudToggle').addEventListener('click', function () { controlAloud('toggle'); });
    $('btnPagerListen').addEventListener('click', function () { startAloudHere(); });
  // 专注模式顶栏与朗读控制条默认隐藏；点击正文/空白区域切换显示，不拦截按钮、面板与侧栏
  document.addEventListener('click', function (e) {
    if (state.view !== 'reader') return;
    var target = e.target;
    if (!target || !target.closest) return;
    if (target.closest('button, a, input, textarea, select, label, #sidebar, #topbar, #appbar, #pager, #aloudBar, #tocPanel, #posPanel, #settingsPanel, #loginOverlay, #loginForm, #tokenBox')) return;
    if (window.getSelection && String(window.getSelection()).trim()) return;
    state.chromeVisible = !state.chromeVisible;
    applyChromeReveal();
    if (state.chromeVisible) {
      scheduleChromeAutoHide();
    } else {
      clearChromeHideTimer();
      $('sidebar').classList.remove('reveal');
      $('pager').classList.remove('reveal');
    }
  });
  // 专注模式下任意点击都重新计时（按钮、面板、侧栏内点击也算），滚动/滚轮/鼠标移动不续时也不触发显示
  document.addEventListener('click', function () {
    if (!document.body.classList.contains('focus-mode')) return;
    if (state.view !== 'reader') return;
    if (focusChromeShown()) scheduleChromeAutoHide();
  }, true);
    $('btnPrevPage').addEventListener('click', function () { turnPage(-1, true); });
    $('btnNextPage').addEventListener('click', function () { turnPage(1, true); });

    $('btnToc').addEventListener('click', openToc);
    $('btnTocClose').addEventListener('click', closeToc);
    $('btnSettings').addEventListener('click', openSettings);
    $('btnSettingsClose').addEventListener('click', closeSettings);
    $('btnPos').addEventListener('click', openPos);
    $('btnPosClose').addEventListener('click', closePos);
    $('posPhone').addEventListener('click', function () { jumpToMark(state.marks.phone); });
    $('posWeb').addEventListener('click', function () { jumpToMark(state.marks.web); });

    $('themeChips').addEventListener('click', function (e) {
      var btn = e.target.closest ? e.target.closest('.chip') : null;
      if (!btn || !btn.dataset.theme) return;
      var theme = btn.dataset.theme;
      updatePrefs(function () { prefs.theme = theme; });
      if (theme === 'phone') syncPhoneStyle();
    });
    $('customBg').addEventListener('input', function () {
      var value = normalizeHex(this.value);
      if (!value) return;
      updatePrefs(function () { prefs.theme = 'custom'; prefs.customBg = value; });
    });
    $('customFg').addEventListener('input', function () {
      var value = normalizeHex(this.value);
      if (!value) return;
      updatePrefs(function () { prefs.theme = 'custom'; prefs.customFg = value; });
    });
    $('customAccent').addEventListener('input', function () {
      var value = normalizeHex(this.value);
      if (!value) return;
      updatePrefs(function () { prefs.theme = 'custom'; prefs.customAccent = value; });
    });
    $('fontChips').addEventListener('click', function (e) {
      var btn = e.target.closest ? e.target.closest('.chip') : null;
      if (!btn || !btn.dataset.font) return;
      updatePrefs(function () { prefs.font = btn.dataset.font; });
    });
    $('fontSizeRange').addEventListener('input', function () {
      var value = Math.round(clampNumber(this.value, 14, 32, DEFAULT_PREFS.fontSize));
      updatePrefs(function () { prefs.fontSize = value; });
    });
    $('lineHeightRange').addEventListener('input', function () {
      var value = clampNumber(this.value, 1.4, 2.8, DEFAULT_PREFS.lineHeight);
      updatePrefs(function () { prefs.lineHeight = value; });
    });
    $('pageWidthRange').addEventListener('input', function () {
      var value = clampNumber(this.value, 560, 1100, DEFAULT_PREFS.pageWidth);
      updatePrefs(function () { prefs.pageWidth = value; });
    });
    $('fontSizeMinus').addEventListener('click', function () { stepPref('fontSize', -1); });
    $('fontSizePlus').addEventListener('click', function () { stepPref('fontSize', 1); });
    $('lineHeightMinus').addEventListener('click', function () { stepPref('lineHeight', -1); });
    $('lineHeightPlus').addEventListener('click', function () { stepPref('lineHeight', 1); });
    $('pageWidthMinus').addEventListener('click', function () { stepPref('pageWidth', -1); });
    $('pageWidthPlus').addEventListener('click', function () { stepPref('pageWidth', 1); });
    $('btnResetPrefs').addEventListener('click', function () {
      updatePrefs(function () {
        prefs.theme = DEFAULT_PREFS.theme;
        prefs.font = DEFAULT_PREFS.font;
        prefs.fontSize = DEFAULT_PREFS.fontSize;
        prefs.lineHeight = DEFAULT_PREFS.lineHeight;
        prefs.pageWidth = DEFAULT_PREFS.pageWidth;
        prefs.customBg = DEFAULT_PREFS.customBg;
        prefs.customFg = DEFAULT_PREFS.customFg;
        prefs.customAccent = DEFAULT_PREFS.customAccent;
      });
      syncPhoneStyle();
    });

    window.addEventListener('resize', function () {
      clearTimeout(resizeTimer);
      resizeTimer = setTimeout(function () {
        var anchor = state.view === 'reader' && state.currentIndex != null ? currentCharPos() : null;
        measureLayout();
        updateRightDock();
        if (anchor != null && state.view === 'reader' && state.currentIndex != null) {
          restoreScroll(anchor);
          updateNav();
          scheduleSave(600, true);
          scheduleAloudFollowCheck();
        }
      }, 160);
    });

    window.addEventListener('scroll', function () {
      if (state.view !== 'reader') return;
      if (state.suppressScroll) return;
      if (state.aloudActive && state.aloudFollow) detachAloudIfNeeded();
      upNavInfo();
      updatePagerButtons();
      scheduleRightDockUpdate();
      scheduleSave(1200);
      scheduleAloudFollowCheck();
    }, { passive: true });

    window.addEventListener('pagehide', function () {
      if (state.view === 'reader') flushProgress(true);
    });
    document.addEventListener('visibilitychange', function () {
      if (document.visibilityState === 'hidden' && state.view === 'reader') flushProgress(true);
      else if (document.visibilityState === 'visible') { syncPhoneStyle(); syncPrefsFromServer(); }
    });

    document.addEventListener('keydown', function (e) {
      if (state.pinned || !$('loginOverlay').hidden) return;
      if (state.view !== 'reader' || e.ctrlKey || e.metaKey || e.altKey) return;
      var tag = (e.target && e.target.tagName) || '';
      if (tag === 'INPUT' || tag === 'TEXTAREA') return;
      if (e.key === 'ArrowLeft' || e.key === 'PageUp' || e.key === 'ArrowUp') {
        e.preventDefault();
        turnPage(-1, true);
      } else if (e.key === 'ArrowRight' || e.key === 'PageDown' || e.key === 'ArrowDown' || e.key === ' ') {
        e.preventDefault();
        turnPage(1, true);
      } else if (e.key === 'f' || e.key === 'F') {
        e.preventDefault();
        setFocusMode(!document.body.classList.contains('focus-mode'));
      } else if (e.key === 'Escape') {
        if (!$('tocPanel').hidden || !$('settingsPanel').hidden || !$('posPanel').hidden) {
          closePanels();
        } else if (document.body.classList.contains('focus-mode')) {
          setFocusMode(false);
        }
      }
    });
  }

  async function boot() {
    var params = new URLSearchParams(location.search || '');
    var pipMode = params.get('pip') === '1';
    loadPrefs();
    if (pipMode) prefs.focusMode = true;
    applyPrefs();
    syncSettingsUI();
    $('btnFocus').textContent = prefs.focusMode ? '退出专注' : '专注';
    $('btnFocus').hidden = true;
    measureLayout();
    bindEvents();
    if (pipMode) {
      document.body.classList.add('pip-mode');
      $('btnPin').hidden = true;
    }
    var resumeBookUrl = '';
    if (!pipMode) {
      try {
        resumeBookUrl = localStorage.getItem('readerweb_resume_after_pin') || '';
        if (resumeBookUrl) localStorage.removeItem('readerweb_resume_after_pin');
      } catch (e) { /* 忽略 */ }
    }
    var data = await storageGet([KEY_SERVER, KEY_TOKEN]);
    serverUrl = normalizeServer(data[KEY_SERVER] || '');
    token = (data[KEY_TOKEN] || '').trim();
    setConn(false);
    if (!serverUrl || !token) {
      showLogin();
    } else {
      await loadBooks();
      if (!pipMode && resumeBookUrl) {
        var resumeBook = null;
        for (var j = 0; j < state.books.length; j++) {
          if (state.books[j].bookUrl === resumeBookUrl) { resumeBook = state.books[j]; break; }
        }
        if (resumeBook) await openBook(resumeBook);
      }
      if (pipMode) {
        var pipBookUrl = params.get('bookUrl') || '';
        if (pipBookUrl) {
          var book = null;
          for (var i = 0; i < state.books.length; i++) {
            if (state.books[i].bookUrl === pipBookUrl) { book = state.books[i]; break; }
          }
          if (!book) book = { bookUrl: pipBookUrl, name: '', author: '' };
          var qIndex = params.has('index') ? Number(params.get('index')) : null;
          var qPos = params.has('pos') ? Number(params.get('pos')) : 0;
          await openBook(book, { index: qIndex, pos: qPos });
        }
      }
    }
    pollProgress();
  }

  boot();
})();
