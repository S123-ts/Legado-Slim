(function () {
  'use strict';

  var $ = function (id) { return document.getElementById(id); };

  var PREFS_KEY = 'readerweb_ext_prefs';
  var KEY_SERVER = 'readerweb_server';
  var KEY_TOKEN = 'readerweb_token';
  var KEY_SERVERS = 'readerweb_servers';
  var FONTS = {
    sans: '-apple-system, "PingFang SC", "Microsoft YaHei", "Noto Sans CJK SC", sans-serif',
    serif: '"Songti SC", "SimSun", "Noto Serif CJK SC", serif',
    kai: '"Kaiti SC", "KaiTi", "STKaiti", serif',
    hei: '"PingFang SC", "Microsoft YaHei", "Noto Sans CJK SC", sans-serif'
  };
  var THEMES = ['phone', 'auto', 'light', 'dark', 'sepia', 'green', 'custom'];
  var DEFAULT_PREFS = {
    theme: 'phone', font: 'sans', fontSize: 19, lineHeight: 1.95, pageWidth: 760, pagePaddingY: 24, brightness: 100, pageMode: 'vertical', focusMode: true, brightnessTouched: false,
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
  var serverList = [];
  var serverProbe = {};
  var connState = 'unknown';
  var token = '';
  var layout = { top: 56, pager: 56 };
  var resizeTimer = 0;
  var toastTimer = 0;
  var aloudCheckTimer = 0;
  var dockTimer = 0;
  var CHROME_IDLE_MS = 5000;
  var wheelAcc = 0;
  var wheelLastAt = 0;
  var wheelLockUntil = 0;
  var touchState = { active: false, x: 0, y: 0, at: 0 };
  var lastSwipeAt = 0;
  var hAnimSeq = 0;
  var hAnimUntil = 0;
  // 章节预加载内存缓存上限：最多缓存章节数与总字符数（超出按 LRU 淘汰），防止长时间阅读内存膨胀
  var CHAPTER_CACHE_MAX = 10;
  var CHAPTER_CACHE_MAX_CHARS = 400000;
  var PRELOAD_DEBOUNCE_MS = 120;
  var PRELOAD_RETRY_MS = 3000;
  var PRELOAD_MAX_RETRIES = 3;

  function invalidatePages() {
    state.pageStarts = null;
    state.hCols = null;
    // 翻页动画进行中保留目标页：measureLayout 触发的失效若清空 hPage，会按中间 scrollLeft 反算错页
    if (Date.now() >= hAnimUntil) state.hPage = null;
  }

  var state = {
    view: 'shelf',
    books: [],
    filter: '',
    book: null,
    chapters: [],
    tocButtons: [],
    marks: { phone: null, web: null, history: [] },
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
    // 用户手动翻页/跳转后置 true：朗读状态抖动（短暂未激活）或恢复时不再把页面拉回朗读位置，等朗读读到当前页才恢复跟随
    aloudDetached: false,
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
    failoverBusy: false,
    pinned: false,
    pipWindow: null,
    suppressScroll: false,
    pageStarts: null,
    hCols: null,
    hPage: null,
    chapterCache: {},
    chapterCacheOrder: [],
    chapterCacheChars: 0,
    preloadSeq: 0,
    preloadTimer: 0,
    preloadIndex: -1,
    preloadRetries: 0,
    replaceRules: [],
    searchResults: [],
    searchQuery: '',
    searchSummary: null,
    searchBusy: false,
    searchSeq: 0,
    searchAbort: null,
    searchHitEl: null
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
      prefs.pagePaddingY = Math.round(clampNumber(stored.pagePaddingY, 0, 120, DEFAULT_PREFS.pagePaddingY));
      // 亮度默认 100（不压暗）；旧数据无手动标记时，90 为旧默认按新默认处理，其它值视为手动设定保留
      prefs.brightnessTouched = typeof stored.brightnessTouched === 'boolean'
        ? stored.brightnessTouched
        : (typeof stored.brightness === 'number' && stored.brightness !== 90);
      prefs.brightness = prefs.brightnessTouched ? Math.round(clampNumber(stored.brightness, 50, 100, DEFAULT_PREFS.brightness)) : DEFAULT_PREFS.brightness;
      if (stored.pageMode === 'vertical' || stored.pageMode === 'horizontal') prefs.pageMode = stored.pageMode;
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
        pagePaddingY: prefs.pagePaddingY,
        brightness: prefs.brightness,
        brightnessTouched: prefs.brightnessTouched,
        pageMode: prefs.pageMode,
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
    '--appbar-bg', '--appbar-fg', '--appbar-border', '--appbar-muted', '--appbar-hover',
    '--aloud-bg', '--select-bg', '--accent', '--accent-fg'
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

  // WCAG 相对亮度与对比度：用于派生主题保证次要文字 ≥4.5:1、强调色上文字取对比更大的一侧
  function relLuminance(hex) {
    var c = hexRgb(hex) || [255, 255, 255];
    var out = [];
    for (var i = 0; i < 3; i++) {
      var v = c[i] / 255;
      out.push(v <= 0.03928 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4));
    }
    return 0.2126 * out[0] + 0.7152 * out[1] + 0.0722 * out[2];
  }
  function contrastRatio(a, b) {
    var la = relLuminance(a);
    var lb = relLuminance(b);
    var hi = Math.max(la, lb);
    var lo = Math.min(la, lb);
    return (hi + 0.05) / (lo + 0.05);
  }
  // 在 bg→fg 之间二分求最小混合权重，使 muted 与 bg 对比度 ≥4.5:1（上限 0.85）
  function pickMuted(bg, fg) {
    var lo = 0.45;
    var hi = 0.85;
    var top = mixHex(bg, fg, hi);
    if (contrastRatio(top, bg) < 4.5) return top;
    for (var i = 0; i < 16; i++) {
      var mid = (lo + hi) / 2;
      if (contrastRatio(mixHex(bg, fg, mid), bg) >= 4.5) hi = mid;
      else lo = mid;
    }
    return mixHex(bg, fg, hi);
  }
  function pickAccentFg(accent) {
    return contrastRatio('#111111', accent) > contrastRatio('#ffffff', accent) ? '#111111' : '#ffffff';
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
    s.setProperty('--muted', pickMuted(bg, fg));
    s.setProperty('--line', mixHex(bg, fg, 0.16));
    s.setProperty('--line-soft', mixHex(bg, fg, 0.08));
    s.setProperty('--card', mixHex(bg, fg, 0.02));
    s.setProperty('--sidebar', mixHex(bg, fg, 0.05));
    s.setProperty('--sidebar-hover', rgbaHex(fg, 0.1));
    s.setProperty('--sidebar-active', rgbaHex(accent, 0.14));
    s.setProperty('--bar', rgbaHex(bg, 0.92));
    // 顶栏跟随书内配色（手机/自定义主题原先沿用预设深色顶栏，与正文底色脱节）
    s.setProperty('--appbar-bg', mixHex(bg, fg, 0.06));
    s.setProperty('--appbar-fg', fg);
    s.setProperty('--appbar-border', mixHex(bg, fg, 0.16));
    s.setProperty('--appbar-muted', mixHex(bg, fg, 0.62));
    s.setProperty('--appbar-hover', rgbaHex(fg, 0.1));
    s.setProperty('--aloud-bg', rgbaHex(accent, 0.16));
    s.setProperty('--select-bg', rgbaHex(accent, relLuminance(bg) < 0.5 ? 0.38 : 0.24));
    s.setProperty('--accent', accent);
    s.setProperty('--accent-fg', pickAccentFg(accent));
    s.colorScheme = relLuminance(bg) < 0.5 ? 'dark' : 'light';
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
    root.style.setProperty('--page-pad-y', Math.max(0, Number(prefs.pagePaddingY) || 0) + 'px');
    // 亮度百分比换算成黑色蒙层不透明度：100% 无遮罩，50% 最暗（0.5）
    root.style.setProperty('--dim-opacity', String(Math.max(0, 100 - Math.round(clampNumber(prefs.brightness, 50, 100, DEFAULT_PREFS.brightness))) / 100));
    root.style.setProperty('--reader-font', FONTS[prefs.font] || FONTS.sans);
    invalidatePages();
    if (document.body) {
      var horizontal = prefs.pageMode === 'horizontal';
      document.body.classList.toggle('page-horizontal', horizontal);
      if (horizontal) {
        state.suppressScroll = true;
        window.scrollTo(0, 0);
        requestAnimationFrame(function () {
          requestAnimationFrame(function () { state.suppressScroll = false; });
        });
      } else {
        var rv = $('readerView');
        if (rv) rv.scrollLeft = 0;
      }
    }
  }

  function syncSettingsUI() {
    $('fontSizeRange').value = String(prefs.fontSize);
    $('lineHeightRange').value = String(prefs.lineHeight);
    $('pageWidthRange').value = String(prefs.pageWidth);
    $('pagePaddingRange').value = String(prefs.pagePaddingY);
    $('brightnessRange').value = String(prefs.brightness);
    $('fontSizeVal').textContent = prefs.fontSize + 'px';
    $('lineHeightVal').textContent = String(parseFloat(prefs.lineHeight.toFixed(2)));
    $('pageWidthVal').textContent = prefs.pageWidth + 'px';
    $('pagePaddingVal').textContent = prefs.pagePaddingY + 'px';
    $('brightnessVal').textContent = prefs.brightness + '%';
    Array.prototype.forEach.call(document.querySelectorAll('#themeChips .chip'), function (el) {
      el.classList.toggle('active', el.dataset.theme === prefs.theme);
    });
    Array.prototype.forEach.call(document.querySelectorAll('#fontChips .chip'), function (el) {
      el.classList.toggle('active', el.dataset.font === prefs.font);
    });
    Array.prototype.forEach.call(document.querySelectorAll('#pageModeChips .chip'), function (el) {
      el.classList.toggle('active', el.dataset.pageMode === prefs.pageMode);
    });
    var pageModeBtn = $('btnPageMode');
    if (pageModeBtn) {
      var nextMode = prefs.pageMode === 'horizontal' ? 'vertical' : 'horizontal';
      pageModeBtn.dataset.pageMode = nextMode;
      pageModeBtn.textContent = nextMode === 'horizontal' ? '左右翻页' : '上下翻页';
      pageModeBtn.title = '切换为' + pageModeBtn.textContent;
    }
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
    measureLayout();
    syncSettingsUI();
    if (!opts.remote) {
      if (!opts.derived) {
        prefsHasLocal = true;
        prefsDirty = true;
        schedulePushPrefs();
      }
      savePrefs();
    }
    // keepScroll（如调亮度，只改遮罩不改排版）：不重定位，避免跨页长段的续页被拉回段首
    if (anchor != null && !opts.keepScroll) {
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

  function displayServer(u) {
    return u ? u.replace(/^https?:\/\//, '') : '';
  }

  function normalizeServerList(raw) {
    var out = [];
    if (!Array.isArray(raw)) return out;
    for (var i = 0; i < raw.length; i++) {
      var u = normalizeServer(raw[i]);
      if (u && out.indexOf(u) < 0) out.push(u);
    }
    return out;
  }

  async function saveServerList() {
    var store = {};
    store[KEY_SERVERS] = serverList;
    await storageSet(store);
  }

  // 探测地址是否为本服务：/api/style 未认证 401、已认证 200；只认这两个状态，避免 failover 把 token 发给同网段其它 HTTP 服务
  function probeServer(base, timeoutMs) {
    return new Promise(function (resolve) {
      var done = false;
      var ctrl = (typeof AbortController !== 'undefined') ? new AbortController() : null;
      var timer = setTimeout(function () {
        if (done) return;
        done = true;
        try { if (ctrl) ctrl.abort(); } catch (e) { /* 忽略 */ }
        resolve(false);
      }, timeoutMs || 1500);
      var opts = { cache: 'no-store' };
      if (ctrl) opts.signal = ctrl.signal;
      fetch(base + '/api/style', opts).then(function (r) {
        if (done) return;
        done = true;
        clearTimeout(timer);
        // 只认本服务的响应特征（/api/style 未认证返回 401，带凭据 200）；
        // 404/403/其它状态可能是同网段别的 HTTP 服务，failover 切过去会把 token 发给它
        resolve(!!r && (r.status === 401 || r.status === 200));
      }).catch(function () {
        if (done) return;
        done = true;
        clearTimeout(timer);
        resolve(false);
      });
    });
  }

  function serverStateText(u) {
    if (u === serverUrl) {
      if (connState === 'on') return '已连接';
      if (connState === 'off') return '未连接';
      return '检测中';
    }
    if (serverProbe[u] === true) return '可连接';
    if (serverProbe[u] === false) return '无响应';
    return '检测中';
  }

  function renderServerList() {
    var box = $('serverList');
    if (!box) return;
    box.replaceChildren();
    serverList.forEach(function (u) {
      var item = document.createElement('div');
      item.className = 'server-item' + (u === serverUrl ? ' active' : '');
      item.dataset.url = u;
      var dot = document.createElement('span');
      var dotOn = u === serverUrl ? connState === 'on' : serverProbe[u] === true;
      var dotOff = u === serverUrl ? connState === 'off' : serverProbe[u] === false;
      dot.className = 'server-dot' + (dotOn ? ' on' : (dotOff ? ' off' : ''));
      var url = document.createElement('button');
      url.type = 'button';
      url.className = 'server-url';
      url.textContent = displayServer(u);
      url.title = '切换到 ' + displayServer(u);
      var stateEl = document.createElement('span');
      stateEl.className = 'server-state';
      stateEl.textContent = serverStateText(u);
      var del = document.createElement('button');
      del.type = 'button';
      del.className = 'server-del';
      del.textContent = '删除';
      del.dataset.url = u;
      item.appendChild(dot);
      item.appendChild(url);
      item.appendChild(stateEl);
      item.appendChild(del);
      box.appendChild(item);
    });
  }

  async function refreshServerStatus() {
    serverProbe = {};
    renderServerList();
    await Promise.all(serverList.map(function (u) {
      return probeServer(u, 1500).then(function (ok) {
        serverProbe[u] = !!ok;
        renderServerList();
      });
    }));
  }

  async function switchServer(url) {
    url = normalizeServer(url);
    if (!url || serverList.indexOf(url) < 0 || url === serverUrl) {
      renderServerList();
      return;
    }
    serverUrl = url;
    var store = {};
    store[KEY_SERVER] = serverUrl;
    await storageSet(store);
    setConn(undefined);
    renderServerList();
    if (!token) { showLogin(''); return; }
    await loadBooks();
  }

  async function removeServer(url) {
    var idx = serverList.indexOf(url);
    if (idx < 0) return;
    serverList.splice(idx, 1);
    var removedCurrent = url === serverUrl;
    var store = {};
    store[KEY_SERVERS] = serverList;
    if (removedCurrent) {
      serverUrl = serverList[0] || '';
      store[KEY_SERVER] = serverUrl;
    }
    await storageSet(store);
    if (removedCurrent) {
      setConn(undefined);
      renderServerList();
      if (serverUrl && token) { await loadBooks(); return; }
      if (!serverUrl) showLogin('');
      return;
    }
    renderServerList();
  }

  // 当前地址连不上时，依次尝试列表里的其它地址（内网 IP 变化自动切）
  async function failoverServer() {
    if (state.failoverBusy || serverList.length <= 1) return false;
    state.failoverBusy = true;
    try {
      for (var i = 0; i < serverList.length; i++) {
        var cand = serverList[i];
        if (!cand || cand === serverUrl) continue;
        var ok = await probeServer(cand, 1200);
        serverProbe[cand] = !!ok;
        if (!ok) continue;
        serverUrl = cand;
        var store = {};
        store[KEY_SERVER] = serverUrl;
        await storageSet(store);
        setConn(undefined);
        if (!$('settingsPanel').hidden) renderServerList();
        return true;
      }
      return false;
    } finally {
      state.failoverBusy = false;
    }
  }

  function setConn(ok) {
    connState = ok === true ? 'on' : (ok === false ? 'off' : 'unknown');
    var dot = $('connDot');
    dot.classList.toggle('on', !!ok);
    dot.classList.toggle('off', ok === false);
    var label = serverUrl ? displayServer(serverUrl) + (ok === false ? ' · 未连接' : '') : '未连接';
    $('serverLabel').textContent = label;
    if ($('serverList') && !$('settingsPanel').hidden) renderServerList();
  }

  function showLogin(message) {
    hideSelBar();
    closeRuleDialog();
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
      if (serverList.indexOf(serverUrl) < 0) serverList.push(serverUrl);
      var loginStore = { readerweb_server: serverUrl, readerweb_token: token };
      loginStore[KEY_SERVERS] = serverList;
      await storageSet(loginStore);
      hideLogin();
      await loadBooks();
    } catch (err) {
      $('loginError').textContent = err.message || '连接失败';
      $('loginError').hidden = false;
    } finally {
      $('loginSubmit').disabled = false;
    }
  }

  async function api(path, options, noFailover) {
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
      if (e && e.name === 'AbortError') {
        var aborted = new Error('aborted');
        aborted.aborted = true;
        throw aborted;
      }
      setConn(false);
      if (!noFailover && await failoverServer()) {
        return api(path, options, true);
      }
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
      pagePaddingY: prefs.pagePaddingY,
      brightness: prefs.brightness,
      brightnessTouched: prefs.brightnessTouched,
      pageMode: prefs.pageMode,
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
    if (typeof p.pagePaddingY === 'number' && isFinite(p.pagePaddingY)) prefs.pagePaddingY = Math.round(clampNumber(p.pagePaddingY, 0, 120, prefs.pagePaddingY));
    if (typeof p.brightnessTouched === 'boolean') prefs.brightnessTouched = p.brightnessTouched;
    else if (typeof p.brightness === 'number' && isFinite(p.brightness) && p.brightness !== 90) prefs.brightnessTouched = true;
    if (typeof p.brightness === 'number' && isFinite(p.brightness)) prefs.brightness = prefs.brightnessTouched ? Math.round(clampNumber(p.brightness, 50, 100, prefs.brightness)) : DEFAULT_PREFS.brightness;
    if (p.pageMode === 'vertical' || p.pageMode === 'horizontal') prefs.pageMode = p.pageMode;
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
    measureLayout();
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
    closeReplace();
    closeSearch();
    closeRuleDialog();
    hideSelBar();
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
        detachAloudByUser();
        loadChapter(chapter.index, 0, true);
      });
      list.appendChild(btn);
      state.tocButtons.push(btn);
    });
  }

  var panelReturnFocus = null;

  function rememberPanelFocus() {
    var el = document.activeElement;
    if (el && el !== document.body && !panelReturnFocus) panelReturnFocus = el;
  }

  function focusPanel(panel) {
    if (!panel) return;
    var btn = panel.querySelector('.panel-head button');
    if (btn && typeof btn.focus === 'function') btn.focus();
    else if (typeof panel.focus === 'function') panel.focus();
  }

  function restorePanelFocusIfAllClosed() {
    if (anyPanelOpen()) return;
    var el = panelReturnFocus;
    panelReturnFocus = null;
    if (el && typeof el.focus === 'function') el.focus();
  }

  function openToc() {
    if (!anyPanelOpen()) rememberPanelFocus();
    closeSettings(true);
    closePos(true);
    closeReplace(true);
    closeSearch(true);
    hideSelBar();
    var panel = $('tocPanel');
    panel.hidden = false;
    focusPanel(panel);
    updateNav();
  }

  function closeToc(silent) {
    var panel = $('tocPanel');
    if (panel.hidden) return;
    panel.hidden = true;
    if (!silent) restorePanelFocusIfAllClosed();
  }

  function openSettings() {
    if (!anyPanelOpen()) rememberPanelFocus();
    closeToc(true);
    closePos(true);
    closeReplace(true);
    closeSearch(true);
    hideSelBar();
    syncSettingsUI();
    loadAiConfig();
    $('serverInput').value = serverUrl ? displayServer(serverUrl) : '';
    renderServerList();
    var panel = $('settingsPanel');
    panel.hidden = false;
    focusPanel(panel);
    syncPhoneStyle();
    syncPrefsFromServer();
    refreshServerStatus();
  }

  function closeSettings(silent) {
    var panel = $('settingsPanel');
    if (panel.hidden) return;
    panel.hidden = true;
    if (!silent) restorePanelFocusIfAllClosed();
  }

  function normalizeMarks(marks) {
    return {
      phone: (marks && marks.phone) || null,
      web: (marks && marks.web) || null,
      history: (marks && marks.history) || []
    };
  }

  function markLabel(mark) {
    if (!mark || mark.durChapterIndex == null) return '无记录';
    return mark.durChapterTitle || ('第 ' + (mark.durChapterIndex + 1) + ' 章');
  }

  function formatMarkTime(ms) {
    var time = Number(ms) || 0;
    if (!time) return '';
    var diff = Date.now() - time;
    if (diff < 0) diff = 0;
    if (diff < 60000) return '刚刚';
    if (diff < 3600000) return Math.floor(diff / 60000) + ' 分钟前';
    var d = new Date(time);
    var now = new Date();
    var hm = ('0' + d.getHours()).slice(-2) + ':' + ('0' + d.getMinutes()).slice(-2);
    if (d.toDateString() === now.toDateString()) return '今天 ' + hm;
    if (d.toDateString() === new Date(now.getTime() - 86400000).toDateString()) return '昨天 ' + hm;
    var md = ('0' + (d.getMonth() + 1)).slice(-2) + '-' + ('0' + d.getDate()).slice(-2);
    if (d.getFullYear() === now.getFullYear()) return md + ' ' + hm;
    return d.getFullYear() + '-' + md;
  }

  // 位置面板只列最近历史位置：双端进度自动同步后手机/电脑位置常相同，双向跳转没有意义
  function renderPos() {
    var list = $('posHistory');
    if (!list) return;
    var history = (state.marks && state.marks.history) || [];
    if (!history.length) {
      var empty = document.createElement('div');
      empty.className = 'pos-empty';
      empty.textContent = '暂无历史位置';
      list.replaceChildren(empty);
      return;
    }
    var frag = document.createDocumentFragment();
    history.forEach(function (mark) {
      var btn = document.createElement('button');
      btn.className = 'pos-item';
      btn.type = 'button';
      var label = document.createElement('span');
      label.className = 'pos-label';
      label.textContent = formatMarkTime(mark.durChapterTime) || '历史位置';
      var title = document.createElement('span');
      title.className = 'pos-title';
      title.textContent = markLabel(mark);
      btn.appendChild(label);
      btn.appendChild(title);
      btn.addEventListener('click', function () { jumpToMark(mark); });
      frag.appendChild(btn);
    });
    list.replaceChildren(frag);
  }

  async function openPos() {
    if (!anyPanelOpen()) rememberPanelFocus();
    closeToc(true);
    closeSettings(true);
    closeReplace(true);
    closeSearch(true);
    hideSelBar();
    if (state.book) {
      try {
        var data = await api('/api/marks?bookUrl=' + encodeURIComponent(state.book.bookUrl));
        if (data && data.marks) state.marks = normalizeMarks(data.marks);
      } catch (e) { /* 保留上次显示 */ }
    }
    updateRightDock();
    renderPos();
    var panel = $('posPanel');
    panel.hidden = false;
    focusPanel(panel);
  }

  function closePos(silent) {
    var panel = $('posPanel');
    if (panel.hidden) return;
    panel.hidden = true;
    if (!silent) restorePanelFocusIfAllClosed();
  }

  // 点正文时先收起已打开的面板（目录/位置/设置/替换；设置项改动即时自动保存）
  function anyPanelOpen() {
    return !$('settingsPanel').hidden || !$('tocPanel').hidden || !$('posPanel').hidden ||
      !$('replacePanel').hidden || !$('searchPanel').hidden || !$('ruleDialog').hidden;
  }

  function closeOpenPanels() {
    if (!anyPanelOpen()) return false;
    closeToc();
    closePos();
    closeSettings();
    closeReplace();
    closeSearch();
    closeRuleDialog();
    return true;
  }

  // 焦点陷阱：面板打开时 Tab / Shift+Tab 仅在面板内循环，首尾回绕（不落到背后正文）
  function activePanel() {
    if (!$('ruleDialog').hidden) return $('ruleDialog');
    if (!$('tocPanel').hidden) return $('tocPanel');
    if (!$('posPanel').hidden) return $('posPanel');
    if (!$('settingsPanel').hidden) return $('settingsPanel');
    if (!$('replacePanel').hidden) return $('replacePanel');
    if (!$('searchPanel').hidden) return $('searchPanel');
    return null;
  }

  function trapPanelTab(e) {
    var panel = activePanel();
    if (!panel) return;
    var nodes = panel.querySelectorAll('button, input, select, textarea, a[href], [tabindex]:not([tabindex="-1"])');
    var list = [];
    for (var i = 0; i < nodes.length; i++) {
      if (!nodes[i].disabled && nodes[i].offsetParent !== null) list.push(nodes[i]);
    }
    if (!list.length) { e.preventDefault(); panel.focus(); return; }
    var first = list[0];
    var last = list[list.length - 1];
    var active = document.activeElement;
    if (e.shiftKey) {
      if (active === first || !panel.contains(active)) { e.preventDefault(); last.focus(); }
    } else if (active === last || !panel.contains(active)) {
      e.preventDefault();
      first.focus();
    }
  }

  function jumpToMark(mark) {
    if (!mark || !state.book) return;
    var target = null;
    for (var i = 0; i < state.chapters.length; i++) {
      if (state.chapters[i].index === mark.durChapterIndex) { target = state.chapters[i]; break; }
    }
    if (!target) {
      toast('未找到该章节');
      return;
    }
    closePos();
    detachAloudByUser();
    // 跳转后短暂屏蔽进度自动对齐，避免旧位置的在途响应把页面拉回去
    state.syncGuardUntil = Date.now() + 3000;
    loadChapter(target.index, mark.durChapterPos || 0, false, true).then(function (ok) {
      if (ok && state.book) scheduleSave(600);
    });
  }

  // ---------- 划词操作条与替换规则管理（Web 端与扩展共用同一套交互） ----------

  var REPLACE_SELECT_MAX = 300;
  var selState = { visible: false, text: '' };
  var selSwallowClick = false;
  var selSuppressUntil = 0;
  var ruleDialogRule = null;
  var ruleDialogBusy = false;
  var ruleDeleteTimers = {};

  function hideSelBar() {
    if (!selState.visible) return;
    selState.visible = false;
    var bar = $('selBar');
    if (bar) bar.hidden = true;
  }

  function clearTextSelection() {
    try {
      var sel = window.getSelection && window.getSelection();
      if (sel && sel.removeAllRanges) sel.removeAllRanges();
    } catch (e) { /* 忽略 */ }
  }

  // 只接受正文（#chapterBody）内的选区，返回文本与包围盒
  function readBodySelection() {
    var sel = window.getSelection && window.getSelection();
    if (!sel || !sel.rangeCount || sel.isCollapsed) return null;
    var body = $('chapterBody');
    if (!body) return null;
    var range = sel.getRangeAt(0);
    if (!body.contains(range.commonAncestorContainer)) return null;
    var text = String(range.toString() || '').trim();
    if (!text) return null;
    var rect = range.getBoundingClientRect();
    if (!rect || (!rect.width && !rect.height)) {
      var rects = range.getClientRects();
      if (!rects || !rects.length) return null;
      rect = rects[rects.length - 1];
    }
    return { text: text, rect: rect };
  }

  function positionSelBar(rect) {
    var bar = $('selBar');
    if (!bar || !rect) return;
    bar.hidden = false;
    selState.visible = true;
    var bw = bar.offsetWidth;
    var bh = bar.offsetHeight;
    var vw = window.innerWidth || 0;
    var vh = window.innerHeight || 0;
    var left = rect.left + rect.width / 2 - bw / 2;
    if (left < 8) left = 8;
    if (left + bw > vw - 8) left = Math.max(8, vw - bw - 8);
    var top = rect.top - bh - 10;
    if (top < 8) top = Math.min(vh - bh - 8, rect.bottom + 10);
    bar.style.left = Math.round(left) + 'px';
    bar.style.top = Math.round(top) + 'px';
  }

  function refreshSelectionBar() {
    if (!selState.visible) return;
    if (state.view !== 'reader' || !state.book || anyPanelOpen()) { hideSelBar(); return; }
    var info = readBodySelection();
    if (!info) { hideSelBar(); return; }
    selState.text = info.text;
    positionSelBar(info.rect);
  }

  function onSelectionChange() {
    if (state.view !== 'reader' || !state.book || anyPanelOpen()) { hideSelBar(); return; }
    var info = readBodySelection();
    if (!info) { hideSelBar(); return; }
    selState.text = info.text;
    positionSelBar(info.rect);
    selSuppressUntil = Date.now() + 260;
  }

  function consumeSelClickGuard() {
    if (selSwallowClick) { selSwallowClick = false; return true; }
    return Date.now() < selSuppressUntil;
  }

  function copySelectedText() {
    var text = selState.text;
    if (!text) return;
    var done = function () {
      toast('已复制');
      hideSelBar();
      clearTextSelection();
    };
    if (navigator.clipboard && navigator.clipboard.writeText) {
      navigator.clipboard.writeText(text).then(done).catch(function () { fallbackCopy(text, done); });
    } else {
      fallbackCopy(text, done);
    }
  }

  function fallbackCopy(text, done) {
    try {
      var ta = document.createElement('textarea');
      ta.value = text;
      ta.setAttribute('readonly', '');
      ta.style.position = 'fixed';
      ta.style.left = '-9999px';
      ta.style.top = '0';
      document.body.appendChild(ta);
      ta.select();
      var ok = document.execCommand('copy');
      document.body.removeChild(ta);
      if (ok) { done(); return; }
    } catch (e) { /* 忽略 */ }
    toast('复制失败');
  }

  function openReplace() {
    if (!anyPanelOpen()) rememberPanelFocus();
    closeToc(true);
    closePos(true);
    closeSettings(true);
    closeSearch(true);
    hideSelBar();
    var modeBar = $('replaceModeBar');
    if (modeBar && !modeBar.dataset.bound) {
      modeBar.dataset.bound = '1';
      $('chkReplaceEnable').addEventListener('change', function () {
        saveReplaceMode({ useReplaceRule: this.checked });
      });
      $('btnReplaceMode').addEventListener('click', function () {
        var br = state.bookReplace || {};
        var manual = !br.manualReplaceRuleEnabled;
        var ids = manual
          ? ((br.selectedRuleIds && br.selectedRuleIds.length)
            ? br.selectedRuleIds
            : (state.replaceRules || []).filter(function (r) { return r.isEnabled; })
              .map(function (r) { return r.id; }))
          : [];
        saveReplaceMode({ manualReplaceRuleEnabled: manual, selectedRuleIds: ids });
      });
    }
    renderReplaceRules();
    var panel = $('replacePanel');
    panel.hidden = false;
    focusPanel(panel);
    refreshReplaceRules();
  }

  function closeReplace(silent) {
    var panel = $('replacePanel');
    if (!panel || panel.hidden) return;
    panel.hidden = true;
    if (!silent) restorePanelFocusIfAllClosed();
  }

  async function refreshReplaceRules() {
    try {
      var data = await api('/api/replace-rules');
      state.replaceRules = (data && data.rules) || [];
      state.bookReplace = (data && data.bookReplace) || null;
      renderReplaceRules();
    } catch (e) {
      if (!e.unauthorized) toast(e.message || '加载替换规则失败');
    }
  }

  function renderReplaceMode() {
    var bar = $('replaceModeBar');
    if (!bar) return;
    var br = state.bookReplace || {};
    var enabled = br.useReplaceRule !== false;
    var manual = !!br.manualReplaceRuleEnabled;
    var rules = state.replaceRules || [];
    var chk = $('chkReplaceEnable');
    var btn = $('btnReplaceMode');
    chk.checked = enabled;
    btn.disabled = !enabled;
    btn.textContent = manual ? '仅选中的规则' : '全部启用规则';
    var active = !enabled ? 0 : (manual
      ? rules.filter(function (r) {
          return r.isEnabled && (br.selectedRuleIds || []).indexOf(r.id) >= 0;
        }).length
      : rules.filter(function (r) { return r.isEnabled; }).length);
    $('replaceModeCount').textContent = active + ' 条';
  }

  async function saveReplaceMode(overrides) {
    try {
      var data = await api('/api/replace-rules/mode', {
        method: 'POST',
        body: JSON.stringify(overrides || {})
      });
      state.replaceRules = (data && data.rules) || [];
      state.bookReplace = (data && data.bookReplace) || null;
      renderReplaceMode();
      renderReplaceRules();
      applyReplaceRulesChanged();
    } catch (e) {
      if (!e.unauthorized) toast(e.message || '操作失败');
      renderReplaceMode();
    }
  }

  function ruleScopeLabel(rule) {
    var scope = (rule.scope || '').trim();
    if (state.book && (rule.bookUrl === state.book.bookUrl || (scope && scope === state.book.name))) return '本书';
    if (rule.bookUrl || scope) return '指定书';
    return '全部';
  }

  function renderReplaceRules() {
    var list = $('replaceList');
    if (!list) return;
    renderReplaceMode();
    var rules = state.replaceRules || [];
    if (!rules.length) {
      var empty = document.createElement('div');
      empty.className = 'pos-empty';
      empty.textContent = '暂无替换规则';
      list.replaceChildren(empty);
      return;
    }
    var frag = document.createDocumentFragment();
    rules.forEach(function (rule) {
      var item = document.createElement('div');
      item.className = 'rule-item' + (rule.isEnabled ? '' : ' off');

      var main = document.createElement('button');
      main.type = 'button';
      main.className = 'rule-main';
      var name = document.createElement('span');
      name.className = 'rule-name';
      name.textContent = rule.name || rule.pattern || '';
      var summary = document.createElement('span');
      summary.className = 'rule-summary';
      summary.textContent = rule.replacement
        ? (rule.pattern || '') + ' → ' + rule.replacement
        : (rule.pattern || '');
      var meta = document.createElement('span');
      meta.className = 'rule-meta';
      var tags = [ruleScopeLabel(rule)];
      if (rule.isRegex) tags.push('正则');
      if (!rule.isEnabled) tags.push('已停用');
      meta.textContent = tags.join(' · ');
      main.appendChild(name);
      main.appendChild(summary);
      main.appendChild(meta);
      main.addEventListener('click', function () { openRuleDialog(rule); });

      var actions = document.createElement('div');
      actions.className = 'rule-actions';
      var toggle = document.createElement('button');
      toggle.type = 'button';
      toggle.className = 'rule-btn';
      toggle.textContent = rule.isEnabled ? '停用' : '启用';
      toggle.addEventListener('click', function () { toggleReplaceRule(rule, toggle); });
      var del = document.createElement('button');
      del.type = 'button';
      del.className = 'rule-btn rule-danger';
      del.textContent = '删除';
      del.addEventListener('click', function () { deleteReplaceRule(rule, del); });
      actions.appendChild(toggle);
      actions.appendChild(del);

      item.appendChild(main);
      item.appendChild(actions);
      frag.appendChild(item);
    });
    list.replaceChildren(frag);
  }

  function replaceRulePayload(rule, overrides) {
    var payload = {
      id: rule.id,
      name: rule.name || '',
      pattern: rule.pattern || '',
      replacement: rule.replacement || '',
      isRegex: !!rule.isRegex,
      isEnabled: !!rule.isEnabled,
      scope: rule.scope || null,
      bookUrl: rule.bookUrl || null
    };
    if (overrides) Object.assign(payload, overrides);
    return payload;
  }

  async function toggleReplaceRule(rule, btn) {
    if (btn) btn.disabled = true;
    try {
      var data = await api('/api/replace-rules/save', {
        method: 'POST',
        body: JSON.stringify(replaceRulePayload(rule, { isEnabled: !rule.isEnabled }))
      });
      state.replaceRules = (data && data.rules) || [];
      state.bookReplace = (data && data.bookReplace) || null;
      renderReplaceRules();
      applyReplaceRulesChanged();
      toast(rule.isEnabled ? '已停用' : '已启用');
    } catch (e) {
      if (btn) btn.disabled = false;
      if (!e.unauthorized) toast(e.message || '操作失败');
    }
  }

  async function deleteReplaceRule(rule, btn) {
    if (!btn) return;
    if (btn.dataset.confirm !== '1') {
      btn.dataset.confirm = '1';
      btn.textContent = '确认';
      clearTimeout(ruleDeleteTimers[rule.id]);
      ruleDeleteTimers[rule.id] = setTimeout(function () {
        delete ruleDeleteTimers[rule.id];
        btn.dataset.confirm = '';
        btn.textContent = '删除';
      }, 2600);
      return;
    }
    clearTimeout(ruleDeleteTimers[rule.id]);
    delete ruleDeleteTimers[rule.id];
    btn.disabled = true;
    try {
      var data = await api('/api/replace-rules/delete', {
        method: 'POST',
        body: JSON.stringify({ id: rule.id })
      });
      state.replaceRules = (data && data.rules) || [];
      state.bookReplace = (data && data.bookReplace) || null;
      renderReplaceRules();
      applyReplaceRulesChanged();
      toast('已删除');
    } catch (e) {
      btn.disabled = false;
      btn.dataset.confirm = '';
      btn.textContent = '删除';
      if (!e.unauthorized) toast(e.message || '删除失败');
    }
  }

  function setRuleError(message) {
    var el = $('ruleError');
    if (!el) return;
    el.textContent = message || '';
    el.hidden = !message;
  }

  function openRuleDialog(rule, prefill) {
    prefill = prefill || {};
    hideSelBar();
    clearTextSelection();
    ruleDialogRule = rule || null;
    var isEdit = !!rule;
    $('ruleDialogTitle').textContent = isEdit ? '编辑替换规则' : '新增替换规则';
    $('ruleName').value = isEdit ? (rule.name || '') : '';
    $('rulePattern').value = isEdit ? (rule.pattern || '') : (prefill.pattern || '');
    $('ruleReplacement').value = isEdit ? (rule.replacement || '') : '';
    $('ruleRegex').checked = isEdit ? !!rule.isRegex : (prefill.isRegex === true);
    $('ruleEnabled').checked = isEdit ? !!rule.isEnabled : true;
    $('ruleAiDesc').value = '';
    $('ruleAiSample').value = prefill.sample || '';
    $('ruleAiPaste').value = '';
    setRuleAiStatus('');
    setRuleAiPreview(null);
    toggleRuleAi(false);
    var scopeBook = $('ruleScopeBook');
    var scoped = isEdit && !!(rule.bookUrl || (rule.scope && rule.scope.trim()));
    scopeBook.checked = isEdit ? scoped : (!!state.book && prefill.scopeBook !== false);
    scopeBook.disabled = !state.book && !isEdit;
    setRuleError('');
    $('ruleSave').disabled = false;
    ruleDialogBusy = false;
    $('ruleDialog').hidden = false;
    var focusEl = isEdit ? $('ruleName') : (prefill.pattern ? $('ruleReplacement') : $('rulePattern'));
    setTimeout(function () {
      try { focusEl.focus(); } catch (e) { /* 忽略 */ }
    }, 0);
  }

  function closeRuleDialog() {
    var dialog = $('ruleDialog');
    if (!dialog || dialog.hidden) return;
    dialog.hidden = true;
    ruleDialogRule = null;
    ruleDialogBusy = false;
  }

  async function submitRuleDialog(e) {
    if (e && e.preventDefault) e.preventDefault();
    if (ruleDialogBusy) return;
    var pattern = $('rulePattern').value.trim();
    if (!pattern) { setRuleError('匹配内容不能为空'); return; }
    var isRegex = $('ruleRegex').checked;
    // 正则合法性交给服务端 Java Pattern 校验（JS RegExp 不认 (?m)/(?i) 等 Java 内联标志）
    var name = $('ruleName').value.trim();
    var replacement = $('ruleReplacement').value;
    var scope = null;
    var bookUrl = null;
    if ($('ruleScopeBook').checked) {
      var orig = ruleDialogRule;
      var origScoped = orig && !!(orig.bookUrl || (orig.scope && orig.scope.trim()));
      if (origScoped) {
        scope = orig.scope || null;
        bookUrl = orig.bookUrl || null;
      } else if (state.book) {
        scope = state.book.name || state.book.bookUrl || null;
        bookUrl = state.book.bookUrl || null;
      }
    }
    var payload = {
      id: ruleDialogRule ? ruleDialogRule.id : null,
      name: name,
      pattern: pattern,
      replacement: replacement,
      isRegex: isRegex,
      isEnabled: $('ruleEnabled').checked,
      scope: scope,
      bookUrl: bookUrl
    };
    ruleDialogBusy = true;
    $('ruleSave').disabled = true;
    setRuleError('');
    try {
      var data = await api('/api/replace-rules/save', {
        method: 'POST',
        body: JSON.stringify(payload)
      });
      ruleDialogBusy = false;
      state.replaceRules = (data && data.rules) || [];
      state.bookReplace = (data && data.bookReplace) || null;
      var wasEdit = !!ruleDialogRule;
      closeRuleDialog();
      renderReplaceRules();
      applyReplaceRulesChanged();
      toast(wasEdit ? '已保存' : '已添加');
    } catch (err) {
      ruleDialogBusy = false;
      $('ruleSave').disabled = false;
      if (!err.unauthorized) setRuleError(err.message || '保存失败');
    }
  }

  // 规则变更后清空章节缓存并重载当前章节，保持页首段落位置不变
  function applyReplaceRulesChanged() {
    if (state.view !== 'reader' || !state.book || state.currentIndex == null) return;
    var anchor = currentParagraph();
    var pos = anchor ? anchor.start : currentCharPos();
    var index = state.currentIndex;
    hideSelBar();
    clearTextSelection();
    clearChapterCache();
    loadChapter(index, pos, false, true).then(function () {
      if (state.book && state.currentIndex === index) schedulePreload(index);
    });
  }

  function bindBarAction(btn, handler) {
    if (!btn) return;
    var handledAt = 0;
    btn.addEventListener('click', function (e) {
      e.preventDefault();
      e.stopPropagation();
      if (Date.now() - handledAt < 600) return;
      handler();
    });
    btn.addEventListener('pointerdown', function (e) {
      if (e.pointerType === 'touch') {
        e.preventDefault();
        handledAt = Date.now();
        handler();
      }
    });
  }

  function bindReplaceFeature() {
    var btnReplace = $('btnReplace');
    if (btnReplace) btnReplace.addEventListener('click', openReplace);
    $('btnReplaceClose').addEventListener('click', function () { closeReplace(); });
    $('btnAddRule').addEventListener('click', function () { openRuleDialog(null, { scopeBook: true }); });
    $('ruleForm').addEventListener('submit', submitRuleDialog);
    $('ruleCancel').addEventListener('click', closeRuleDialog);
    $('ruleDialogBackdrop').addEventListener('click', closeRuleDialog);
    bindBarAction($('selCopy'), copySelectedText);
    bindBarAction($('selReplace'), function () {
      var text = selState.text;
      hideSelBar();
      clearTextSelection();
      if (!text) return;
      if (text.length > REPLACE_SELECT_MAX) {
        toast('选中内容过长');
        return;
      }
      openRuleDialog(null, { pattern: text, isRegex: false, scopeBook: true, sample: text });
    });
    var bar = $('selBar');
    if (bar) {
      bar.addEventListener('mousedown', function (e) { e.preventDefault(); });
    }
    document.addEventListener('mousedown', function (e) {
      if (!selState.visible) return;
      if (e.target && e.target.closest && e.target.closest('#selBar')) return;
      selSwallowClick = true;
      setTimeout(function () { selSwallowClick = false; }, 400);
    }, true);
    document.addEventListener('touchstart', function (e) {
      if (!selState.visible) return;
      if (e.target && e.target.closest && e.target.closest('#selBar')) return;
      selSwallowClick = true;
      setTimeout(function () { selSwallowClick = false; }, 400);
    }, { capture: true, passive: true });
    document.addEventListener('selectionchange', onSelectionChange);
  }

  // ---------- 全书搜索（当前书已缓存章节） ----------

  // 分批搜索参数：每批章节数与结果上限（对应 /api/search 的 count/limit）
  var SEARCH_BATCH_CHAPTERS = 60;
  var SEARCH_MAX_RESULTS = 200;

  function openSearch() {
    if (!anyPanelOpen()) rememberPanelFocus();
    closeToc(true);
    closePos(true);
    closeSettings(true);
    closeReplace(true);
    hideSelBar();
    renderSearchResults();
    var panel = $('searchPanel');
    panel.hidden = false;
    focusPanel(panel);
    setTimeout(function () {
      try { $('searchInput').focus(); } catch (e) { /* 忽略 */ }
    }, 0);
  }

  function closeSearch(silent) {
    var panel = $('searchPanel');
    if (!panel || panel.hidden) return;
    cancelSearch(true);
    panel.hidden = true;
    if (!silent) restorePanelFocusIfAllClosed();
  }

  function setSearchStatus(text) {
    var el = $('searchStatus');
    if (!el) return;
    el.textContent = text || '';
    el.hidden = !text;
  }

  function clearSearchHit() {
    if (state.searchHitEl) {
      state.searchHitEl.classList.remove('search-hit');
      state.searchHitEl = null;
    }
  }

  function abortSearchRequest() {
    if (state.searchAbort) {
      try { state.searchAbort.abort(); } catch (e) { /* 忽略 */ }
      state.searchAbort = null;
    }
  }

  // 取消在途搜索：seq 失效 + 中止当前 fetch，关闭面板或切书后手机端不再继续跑
  function cancelSearch(keepStatus) {
    abortSearchRequest();
    if (!state.searchBusy) return;
    state.searchSeq++;
    state.searchBusy = false;
    var btn = $('searchSubmit');
    if (btn) btn.disabled = false;
    if (state.searchSummary) {
      state.searchSummary.running = false;
      state.searchSummary.cancelled = true;
    }
    if (!keepStatus) setSearchStatus(searchStatusText(state.searchSummary));
  }

  function searchStatusText(summary) {
    if (!summary) return '';
    if (summary.running) {
      return '正在搜索 ' + summary.searched + '/' + (summary.total || '?') + ' 章' +
        (summary.found ? '，命中 ' + summary.found + ' 处' : '');
    }
    var parts = [];
    parts.push(summary.found
      ? ('共 ' + summary.found + ' 处' + (summary.truncated ? '（已截断）' : ''))
      : '没有找到匹配内容');
    if (summary.total > 0) {
      parts.push('已搜 ' + summary.searched + '/' + summary.total + ' 章' +
        (summary.skipped > 0 ? '，' + summary.skipped + ' 章未缓存跳过' : ''));
    }
    if (summary.cancelled) parts.push('已停止');
    return parts.join(' · ');
  }

  function createSearchItem(m) {
    var btn = document.createElement('button');
    btn.type = 'button';
    btn.className = 'search-item';
    var title = document.createElement('span');
    title.className = 'search-item-title';
    title.textContent = m.chapterTitle || ('第 ' + (m.index + 1) + ' 章');
    var snippet = document.createElement('span');
    snippet.className = 'search-item-snippet';
    appendHighlightedSnippet(snippet, m);
    btn.appendChild(title);
    btn.appendChild(snippet);
    btn.addEventListener('click', function () { jumpToSearchMatch(m); });
    return btn;
  }

  async function runSearch() {
    if (state.searchBusy) return;
    if (!state.book) { toast('请先打开一本书'); return; }
    var query = ($('searchInput').value || '').trim();
    if (!query) { toast('请输入搜索内容'); return; }
    var regex = $('searchRegex').checked;
    var bookUrl = state.book.bookUrl;
    var seq = ++state.searchSeq;
    state.searchBusy = true;
    state.searchResults = [];
    state.searchQuery = query;
    state.searchSummary = {
      running: true, total: 0, searched: 0, skipped: 0, found: 0, truncated: false, cancelled: false
    };
    renderSearchResults();
    $('searchSubmit').disabled = true;
    // 分批向手机请求（每批最多 SEARCH_BATCH_CHAPTERS 章）：结果边搜边显示，关面板/切书立即停止
    var start = 0;
    try {
      while (true) {
        if (seq !== state.searchSeq) return;
        var remaining = SEARCH_MAX_RESULTS - state.searchResults.length;
        if (remaining <= 0) { state.searchSummary.truncated = true; break; }
        var controller = null;
        try { controller = new AbortController(); } catch (e) { controller = null; }
        state.searchAbort = controller;
        var data = await api('/api/search?bookUrl=' + encodeURIComponent(bookUrl) +
          '&q=' + encodeURIComponent(query) + '&regex=' + (regex ? '1' : '0') +
          '&start=' + start + '&count=' + SEARCH_BATCH_CHAPTERS + '&limit=' + remaining,
          controller ? { signal: controller.signal } : undefined);
        if (seq !== state.searchSeq) return;
        state.searchAbort = null;
        if (!data) break;
        var summary = state.searchSummary;
        summary.total = data.totalChapters || 0;
        summary.searched += data.searchedChapters || 0;
        summary.skipped += data.skippedChapters || 0;
        var batch = (data.matches || []);
        if (batch.length) {
          state.searchResults = state.searchResults.concat(batch);
          appendSearchResults(batch);
        }
        summary.found = state.searchResults.length;
        if (data.truncated) summary.truncated = true;
        setSearchStatus(searchStatusText(summary));
        if (data.done || summary.truncated) break;
        var next = typeof data.nextStart === 'number'
          ? data.nextStart
          : (start + (data.searchedChapters || 0) + (data.skippedChapters || 0));
        if (next <= start) break;
        start = next;
        // 让出主线程，避免连续渲染掉帧
        await new Promise(function (resolve) { setTimeout(resolve, 0); });
      }
      if (seq !== state.searchSeq) return;
      state.searchSummary.running = false;
      setSearchStatus(searchStatusText(state.searchSummary));
    } catch (e) {
      if (seq !== state.searchSeq) return;
      state.searchSummary.running = false;
      state.searchAbort = null;
      if (e && e.aborted) {
        state.searchSummary.cancelled = true;
        setSearchStatus(searchStatusText(state.searchSummary));
      } else if (!e.unauthorized) {
        setSearchStatus(e.message || '搜索失败');
      }
    } finally {
      if (seq === state.searchSeq) {
        state.searchBusy = false;
        state.searchAbort = null;
        $('searchSubmit').disabled = false;
      }
    }
  }

  function renderSearchResults() {
    var list = $('searchList');
    if (!list) return;
    var matches = state.searchResults || [];
    var summary = state.searchSummary;
    if (summary) setSearchStatus(searchStatusText(summary));
    else setSearchStatus('');
    if (!matches.length) {
      var empty = document.createElement('div');
      empty.className = 'pos-empty';
      empty.textContent = summary && summary.running ? '正在搜索已缓存章节…' : '搜索当前书已缓存章节';
      list.replaceChildren(empty);
      return;
    }
    var frag = document.createDocumentFragment();
    matches.forEach(function (m) { frag.appendChild(createSearchItem(m)); });
    list.replaceChildren(frag);
  }

  // 分批结果到达后追加 DOM，不整表重绘
  function appendSearchResults(newMatches) {
    var list = $('searchList');
    if (!list || !newMatches.length) return;
    var empty = list.querySelector('.pos-empty');
    if (empty) empty.remove();
    var frag = document.createDocumentFragment();
    newMatches.forEach(function (m) { frag.appendChild(createSearchItem(m)); });
    list.appendChild(frag);
  }

  function appendHighlightedSnippet(el, m) {
    var text = m.snippet || '';
    var start = Math.max(0, Math.min(text.length, m.snippetOffset || 0));
    var end = Math.max(start, Math.min(text.length, start + (m.length || 0)));
    if (end <= start) {
      el.textContent = text;
      return;
    }
    el.appendChild(document.createTextNode(text.slice(0, start)));
    var mark = document.createElement('mark');
    mark.textContent = text.slice(start, end);
    el.appendChild(mark);
    el.appendChild(document.createTextNode(text.slice(end)));
  }

  function titleOffsetOf(title) {
    return String(title || '').split('\n').reduce(function (sum, s) {
      var t = s.trim();
      return sum + (t.length ? t.length + 1 : 0);
    }, 0);
  }

  async function jumpToSearchMatch(m) {
    if (!state.book || !m) return;
    closeSearch();
    clearSearchHit();
    if (state.currentIndex !== m.index) {
      var ok = await loadChapter(m.index, 0, false);
      if (!ok || !state.book || state.currentIndex !== m.index) return;
    }
    var pos = titleOffsetOf(state.chapterTitle) + (m.offset || 0);
    restoreScroll(pos);
    var hit = findParagraphForOffset(m.offset || 0);
    if (hit) {
      hit.classList.add('search-hit');
      state.searchHitEl = hit;
    }
    updateNav();
  }

  function findParagraphForOffset(offset) {
    var target = titleOffsetOf(state.chapterTitle) + offset;
    var paragraphs = state.paragraphs || [];
    var chosen = null;
    for (var i = 0; i < paragraphs.length; i++) {
      if (paragraphs[i].start <= target) chosen = paragraphs[i];
      else break;
    }
    return chosen ? chosen.el : null;
  }

  // ---------- AI 写规则：接口配置（存手机本机）与半自动提示词 ----------

  function setAiConfigStatus(text, isError) {
    var el = $('aiConfigStatus');
    if (!el) return;
    el.textContent = text || '';
    el.hidden = !text;
    el.classList.toggle('error', !!isError);
  }

  async function loadAiConfig() {
    try {
      var data = await api('/api/ai/config');
      if (!data) return;
      if ($('aiBaseUrl') && document.activeElement !== $('aiBaseUrl')) $('aiBaseUrl').value = data.baseUrl || '';
      if ($('aiModel') && document.activeElement !== $('aiModel')) $('aiModel').value = data.model || '';
      updateAiKeyPlaceholder(data);
    } catch (e) {
      if (!e.unauthorized) setAiConfigStatus(e.message || '读取 AI 配置失败', true);
    }
  }

  function updateAiKeyPlaceholder(data) {
    var el = $('aiApiKey');
    if (!el) return;
    el.value = '';
    if (data && data.hasKey) {
      el.placeholder = 'API Key 已保存' + (data.keyHint ? '（' + data.keyHint + '）' : '') + '，留空保持不变';
    } else {
      el.placeholder = 'API Key（本地模型可留空）';
    }
  }

  async function saveAiConfig(clearKey) {
    var payload = {
      baseUrl: $('aiBaseUrl').value.trim(),
      model: $('aiModel').value.trim()
    };
    if (clearKey) payload.clearKey = true;
    else {
      var key = $('aiApiKey').value.trim();
      if (key) payload.apiKey = key;
    }
    setAiConfigStatus('');
    try {
      var data = await api('/api/ai/config', { method: 'POST', body: JSON.stringify(payload) });
      if (data) {
        $('aiBaseUrl').value = data.baseUrl || '';
        $('aiModel').value = data.model || '';
        updateAiKeyPlaceholder(data);
      }
      setAiConfigStatus(clearKey ? '已清除 Key' : '已保存');
      setTimeout(function () { setAiConfigStatus(''); }, 1600);
    } catch (e) {
      if (!e.unauthorized) setAiConfigStatus(e.message || '保存失败', true);
    }
  }

  function setRuleAiStatus(text, isError) {
    var el = $('ruleAiStatus');
    if (!el) return;
    el.textContent = text || '';
    el.hidden = !text;
    el.classList.toggle('error', !!isError);
  }

  function setRuleAiPreview(data) {
    var box = $('ruleAiPreviewBox');
    if (!box) return;
    if (!data) {
      box.hidden = true;
      box.replaceChildren();
      return;
    }
    box.replaceChildren();
    var head = document.createElement('div');
    head.textContent = data.matched ? '命中并替换：' : '样本未命中（不会改动正文）';
    box.appendChild(head);
    if (data.matched) {
      var after = document.createElement('div');
      after.textContent = '替换后：' + (data.after || '');
      box.appendChild(after);
    }
    box.hidden = false;
  }

  function toggleRuleAi(forceOpen) {
    var body = $('ruleAiBody');
    if (!body) return;
    var open = forceOpen === true ? true : (forceOpen === false ? false : body.hidden);
    body.hidden = !open;
    $('ruleAiToggle').textContent = open ? '收起' : '展开';
  }

  function buildAiPrompt() {
    var desc = $('ruleAiDesc').value.trim();
    var sample = $('ruleAiSample').value.trim();
    return [
      '你是 Legado 阅读器的替换规则助手。根据描述和样本，生成一条清理正文噪声的替换规则。',
      '只输出一个 JSON 对象，不要输出解释或 Markdown 代码块，字段：',
      '{"name":"规则中文名","pattern":"Java 正则表达式","replacement":"替换文本，删除时为空字符串","isRegex":true}',
      '要求：',
      '1. 只允许纯正则，replacement 禁止以 @js: 开头。',
      '2. 只匹配要删除/替换的噪声本身，不能误删正常正文；整行匹配用 (?m) 与 ^...$，必要时用 \\n? 吃掉换行。',
      '3. 无法生成时输出 {"error":"原因"}。',
      '',
      '描述：' + (desc || '（未填写）'),
      '样本：',
      sample
    ].join('\n');
  }

  function copyRuleAiPrompt() {
    var prompt = buildAiPrompt();
    var done = function () { setRuleAiStatus('提示词已复制，粘贴给任意 AI 后把结果贴回下方'); };
    if (navigator.clipboard && navigator.clipboard.writeText) {
      navigator.clipboard.writeText(prompt).then(done).catch(function () { fallbackCopy(prompt, done); });
    } else {
      fallbackCopy(prompt, done);
    }
  }

  function applyAiRuleResult(data) {
    if (!data) return;
    $('ruleName').value = data.name || '';
    $('rulePattern').value = data.pattern || '';
    $('ruleReplacement').value = data.replacement || '';
    $('ruleRegex').checked = data.isRegex !== false;
  }

  function parseAiResultText(text) {
    var raw = String(text || '').trim();
    if (!raw) return null;
    var cleaned = raw.replace(/```[a-zA-Z]*\s*/g, '').replace(/```/g, '');
    var start = cleaned.indexOf('{');
    var end = cleaned.lastIndexOf('}');
    if (start >= 0 && end > start) {
      var obj = null;
      try { obj = JSON.parse(cleaned.slice(start, end + 1)); } catch (e) { obj = null; }
      if (obj && obj.error) throw new Error(String(obj.error));
      if (obj && obj.pattern) {
        return {
          name: obj.name || '',
          pattern: obj.pattern,
          replacement: obj.replacement || '',
          isRegex: obj.isRegex !== false
        };
      }
    }
    return { name: '', pattern: raw.replace(/^`+|`+$/g, ''), replacement: '', isRegex: true };
  }

  async function ruleAiApply() {
    var paste = $('ruleAiPaste').value.trim();
    if (!paste) { setRuleAiStatus('先粘贴 AI 返回内容', true); return; }
    try {
      var parsed = parseAiResultText(paste);
      if (!parsed || !parsed.pattern) { setRuleAiStatus('无法解析 AI 返回内容', true); return; }
      applyAiRuleResult(parsed);
      setRuleAiStatus('已回填到下方表单，可先预览再保存');
      await previewRuleDialogSample();
    } catch (e) {
      setRuleAiStatus(e.message || '解析失败', true);
    }
  }

  async function ruleAiGenerate() {
    var desc = $('ruleAiDesc').value.trim();
    if (!desc) { setRuleAiStatus('请先填写描述', true); return; }
    var sample = $('ruleAiSample').value.trim();
    var btn = $('ruleAiGenerate');
    if (btn) btn.disabled = true;
    setRuleAiStatus('正在生成…');
    setRuleAiPreview(null);
    try {
      var data = await api('/api/ai/rule', {
        method: 'POST',
        body: JSON.stringify({
          description: desc,
          sample: sample,
          bookName: state.book ? (state.book.name || '') : ''
        })
      });
      applyAiRuleResult(data);
      setRuleAiStatus('已生成并回填，可先预览再保存');
      await previewRuleDialogSample();
    } catch (e) {
      if (!e.unauthorized) setRuleAiStatus(e.message || '生成失败', true);
    } finally {
      if (btn) btn.disabled = false;
    }
  }

  async function previewRuleDialogSample() {
    var pattern = $('rulePattern').value.trim();
    if (!pattern) { setRuleAiStatus('匹配内容为空，无法预览', true); return; }
    var sample = $('ruleAiSample').value;
    if (!sample) { setRuleAiStatus('样本为空，跳过预览'); return; }
    try {
      var data = await api('/api/replace-rules/preview', {
        method: 'POST',
        body: JSON.stringify({
          pattern: pattern,
          replacement: $('ruleReplacement').value,
          isRegex: $('ruleRegex').checked,
          sample: sample
        })
      });
      setRuleAiPreview(data);
      setRuleAiStatus(data && data.matched ? '预览命中，确认无误后点保存' : '预览未命中样本，请检查规则或样本');
    } catch (e) {
      setRuleAiPreview(null);
      if (!e.unauthorized) setRuleAiStatus(e.message || '预览失败', true);
    }
  }

  function bindSearchAndAiFeature() {
    var btnSearch = $('btnSearch');
    if (btnSearch) btnSearch.addEventListener('click', openSearch);
    $('btnSearchClose').addEventListener('click', function () { closeSearch(); });
    $('searchSubmit').addEventListener('click', runSearch);
    $('searchInput').addEventListener('keydown', function (e) {
      if (e.key === 'Enter') {
        e.preventDefault();
        runSearch();
      }
    });
    $('aiSave').addEventListener('click', function () { saveAiConfig(false); });
    $('aiClearKey').addEventListener('click', function () { saveAiConfig(true); });
    $('ruleAiToggle').addEventListener('click', function () { toggleRuleAi(); });
    $('ruleAiGenerate').addEventListener('click', ruleAiGenerate);
    $('ruleAiCopyPrompt').addEventListener('click', copyRuleAiPrompt);
    $('ruleAiApply').addEventListener('click', ruleAiApply);
    $('ruleAiPreview').addEventListener('click', previewRuleDialogSample);
  }

  // ---------- 章节预加载缓存（内存有上限，LRU 淘汰） ----------
  // 手机端按设置项 preDownloadNum 预下载当前章节前后若干章到本地；网页端通过 /api/preload
  // 取这些已缓存章节的正文，切换章节时直接渲染，不再显示「加载中…」或等待网络。

  function clearChapterCache() {
    state.chapterCache = {};
    state.chapterCacheOrder = [];
    state.chapterCacheChars = 0;
    state.preloadSeq++;
    state.preloadIndex = -1;
    state.preloadRetries = 0;
    clearTimeout(state.preloadTimer);
    state.preloadTimer = 0;
  }

  function chapterCacheGet(index) {
    var entry = state.chapterCache[index];
    if (!entry) return null;
    var pos = state.chapterCacheOrder.indexOf(index);
    if (pos >= 0) {
      state.chapterCacheOrder.splice(pos, 1);
      state.chapterCacheOrder.push(index);
    }
    return entry;
  }

  function chapterCacheEvict(keepIndex) {
    while (
      state.chapterCacheOrder.length > CHAPTER_CACHE_MAX ||
      state.chapterCacheChars > CHAPTER_CACHE_MAX_CHARS
    ) {
      var center = state.currentIndex != null ? state.currentIndex : keepIndex;
      var victimPos = -1;
      var victimDist = -1;
      var victimBack = false;
      for (var i = 0; i < state.chapterCacheOrder.length; i++) {
        var idx = state.chapterCacheOrder[i];
        // 当前章节与刚写入的章节不淘汰
        if (idx === keepIndex || idx === state.currentIndex) continue;
        var dist = Math.abs(idx - center);
        var back = idx < center;
        // 优先淘汰离当前章节最远的；距离相同先淘汰已读过的前文，再按最久未用（列表靠前）
        if (victimPos < 0 || dist > victimDist || (dist === victimDist && back && !victimBack)) {
          victimPos = i;
          victimDist = dist;
          victimBack = back;
        }
      }
      if (victimPos < 0) break;
      var victim = state.chapterCacheOrder[victimPos];
      state.chapterCacheOrder.splice(victimPos, 1);
      var entry = state.chapterCache[victim];
      if (entry) state.chapterCacheChars -= entry.chars;
      delete state.chapterCache[victim];
    }
    if (state.chapterCacheChars < 0) state.chapterCacheChars = 0;
  }

  function chapterCachePut(index, title, content) {
    if (typeof index !== 'number' || isNaN(index)) return;
    if (typeof content !== 'string') content = '';
    if (!content.length) return;
    title = title || '';
    var chars = content.length + title.length;
    var old = state.chapterCache[index];
    if (old) {
      state.chapterCacheChars -= old.chars;
      var oldPos = state.chapterCacheOrder.indexOf(index);
      if (oldPos >= 0) state.chapterCacheOrder.splice(oldPos, 1);
    }
    if (chars > CHAPTER_CACHE_MAX_CHARS) {
      if (old) delete state.chapterCache[index];
      return;
    }
    state.chapterCache[index] = { index: index, title: title, content: content, chars: chars };
    state.chapterCacheOrder.push(index);
    state.chapterCacheChars += chars;
    chapterCacheEvict(index);
  }

  function schedulePreload(index) {
    if (!state.book || state.currentIndex !== index) return;
    var bookUrl = state.book.bookUrl;
    if (state.preloadIndex !== index) {
      state.preloadIndex = index;
      state.preloadRetries = 0;
    }
    clearTimeout(state.preloadTimer);
    state.preloadTimer = setTimeout(function () {
      state.preloadTimer = 0;
      prefetchAround(bookUrl, index);
    }, PRELOAD_DEBOUNCE_MS);
  }

  async function prefetchAround(bookUrl, index) {
    var seq = ++state.preloadSeq;
    try {
      var data = await api('/api/preload?bookUrl=' + encodeURIComponent(bookUrl) + '&index=' + index, {}, true);
      if (seq !== state.preloadSeq) return;
      if (!state.book || state.book.bookUrl !== bookUrl) return;
      var list = (data && data.chapters) || [];
      for (var i = 0; i < list.length; i++) {
        var ch = list[i];
        if (!ch || typeof ch.index !== 'number' || typeof ch.content !== 'string') continue;
        if (state.chapterCache[ch.index]) continue;
        chapterCachePut(ch.index, ch.title || '', ch.content);
      }
      // 手机端后台仍在下载：当前章节不变时短间隔重试几次，下载完即可进入缓存
      var pending = (data && data.pending) || [];
      if (pending.length && state.currentIndex === index && state.preloadRetries < PRELOAD_MAX_RETRIES) {
        state.preloadRetries++;
        clearTimeout(state.preloadTimer);
        state.preloadTimer = setTimeout(function () {
          state.preloadTimer = 0;
          if (state.book && state.book.bookUrl === bookUrl && state.currentIndex === index) {
            prefetchAround(bookUrl, index);
          }
        }, PRELOAD_RETRY_MS);
      }
    } catch (e) {
      // 预加载失败静默处理，不影响当前阅读；翻到该章时再按需请求 /api/content
    }
  }

  // ---------- 打开书与章节渲染 ----------

  async function openBook(book, startOverride) {
    try {
      var toc = await api('/api/toc?bookUrl=' + encodeURIComponent(book.bookUrl));
      flushProgress();
      hideSelBar();
      closeRuleDialog();
      closeSearch(true);
      resetPagerAnchor();
      resetAloudState();
      state.aloudDetached = false;
      state.aloudFollow = true;
      clearChromeHideTimer();
      state.chromeVisible = false;
      state.aloudBarVisible = false;
      applyChromeReveal();
      state.marks = { phone: null, web: null, history: [] };
      state.syncGuardUntil = 0;
      state.book = { bookUrl: book.bookUrl, name: toc.name || book.name, author: toc.author || book.author };
      state.chapters = toc.chapters || [];
      state.currentIndex = null;
      state.chapterTitle = '';
      state.paragraphs = [];
      invalidatePages();
      clearChapterCache();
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
        document.title = 'Web看书';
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
    document.body.classList.add('reader-open');
    measureLayout();
    updatePagerButtons();
    updateRightDock();
  }

  function renderChapter(title, content) {
    // 与手机端 TextChapter 偏移体系对齐：标题每个非空行占「行文本长度 + 1（换行）」，
    // 正文每段占「段长 + 1（段尾换行）」；两端一致后朗读 chapterStart 与 durChapterPos 可直接对齐
    hideSelBar();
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
    invalidatePages();
  }

  // ---------- 左右翻页（横向多列分页，一屏一列） ----------

  function isHorizontal() {
    return prefs.pageMode === 'horizontal';
  }

  // 多列宽度与页高由 measureLayout 写入 CSS 变量（--page-w / --page-h）
  function updatePageBox() {
    if (!isHorizontal()) return;
    var rv = $('readerView');
    if (!rv || !rv.clientWidth) return;
    var cs = getComputedStyle(rv);
    var padL = parseFloat(cs.paddingLeft) || 0;
    var padR = parseFloat(cs.paddingRight) || 0;
    var colW = Math.max(160, Math.round(rv.clientWidth - padL - padR));
    var pageH = Math.max(160, Math.round(window.innerHeight - layout.top - layout.pager));
    document.documentElement.style.setProperty('--page-w', colW + 'px');
    document.documentElement.style.setProperty('--page-h', pageH + 'px');
  }

  function hPageGeo() {
    var rv = $('readerView');
    if (!rv) return null;
    var cs = getComputedStyle(rv);
    var padL = parseFloat(cs.paddingLeft) || 0;
    var padR = parseFloat(cs.paddingRight) || 0;
    var gap = parseFloat(cs.columnGap);
    if (!isFinite(gap)) gap = 0;
    var pageW = Math.max(120, rv.clientWidth - padL - padR);
    return {
      rv: rv,
      rvLeft: rv.getBoundingClientRect().left,
      origin: padL,
      step: pageW + gap,
      pageW: pageW
    };
  }

  function hPageCount() {
    var g = hPageGeo();
    if (!g) return 0;
    var max = Math.max(0, g.rv.scrollWidth - g.rv.clientWidth);
    if (max <= 1) return 1;
    return Math.max(1, Math.round(max / g.step) + 1);
  }

  function hClampPage(page) {
    var count = hPageCount();
    if (count <= 0) return 0;
    return Math.max(0, Math.min(count - 1, page));
  }

  function hCurrentPage() {
    var g = hPageGeo();
    if (!g) return 0;
    if (state.hPage != null) return hClampPage(state.hPage);
    return hClampPage(Math.round(g.rv.scrollLeft / g.step));
  }

  // 横向翻页滚动：state.hPage 记录目标页，动画期间 currentPage 仍取目标页，避免中途读数抖动
  function hGoto(page, smooth) {
    var g = hPageGeo();
    if (!g) return;
    var idx = hClampPage(page);
    state.hPage = idx;
    var target = idx * g.step;
    if (g.rv.scrollTop) g.rv.scrollTop = 0;
    hAnimSeq++;
    hAnimUntil = 0;
    if (!smooth) {
      g.rv.scrollLeft = target;
      return;
    }
    var start = g.rv.scrollLeft;
    var dist = target - start;
    if (Math.abs(dist) < 1) { g.rv.scrollLeft = target; return; }
    var seq = hAnimSeq;
    var t0 = Date.now();
    hAnimUntil = t0 + 200;
    function step() {
      if (seq !== hAnimSeq) return;
      var k = Math.min(1, (Date.now() - t0) / 180);
      var e = 1 - Math.pow(1 - k, 3);
      g.rv.scrollLeft = start + dist * e;
      if (k < 1) requestAnimationFrame(step);
      else hAnimUntil = 0;
    }
    requestAnimationFrame(step);
  }

  // 段落内字符在横向内容坐标中的位置（相对第 1 列左缘）
  function paraCharRelX(p, pos) {
    var g = hPageGeo();
    if (!g) return 0;
    var rel = p.el.getBoundingClientRect().left - g.rvLeft - g.origin + g.rv.scrollLeft;
    if (p.len > 0 && p.el.firstChild) {
      var offset = Math.max(0, Math.min(p.len - 1, pos - p.start));
      try {
        var range = document.createRange();
        range.setStart(p.el.firstChild, offset);
        range.setEnd(p.el.firstChild, Math.min(p.len, offset + 1));
        var rect = range.getBoundingClientRect();
        if (rect && (rect.width > 0 || rect.height > 0)) {
          rel = rect.left - g.rvLeft - g.origin + g.rv.scrollLeft;
        }
      } catch (e) { /* 回退到段落位置 */ }
    }
    return rel;
  }

  // 每段起止列缓存（与 pageStarts 同步失效）：用于横向模式下定位「页首段」
  function hParagraphCols() {
    if (state.hCols) return state.hCols;
    var paragraphs = state.paragraphs;
    var cols = [];
    var g = hPageGeo();
    if (g && paragraphs.length) {
      for (var i = 0; i < paragraphs.length; i++) {
        var p = paragraphs[i];
        var sc = Math.floor((paraCharRelX(p, p.start) + 1) / g.step);
        var ec = Math.floor((paraCharRelX(p, p.start + Math.max(0, p.len - 1)) + 1) / g.step);
        if (ec < sc) ec = sc;
        cols.push({ start: sc, end: ec });
      }
    }
    state.hCols = cols;
    return cols;
  }

  // 阅读区手势/滚轮目标过滤：按钮、面板、侧栏、翻页条与信息条不参与翻页手势
  function readerUiTarget(target) {
    if (!target || !target.closest) return true;
    return !!target.closest('button, a, input, textarea, select, label, #sidebar, #topbar, #appbar, #pager, #aloudBar, #tocPanel, #posPanel, #settingsPanel, #replacePanel, #searchPanel, #ruleDialog, #selBar, #loginOverlay, #loginForm, #tokenBox, #chapterInfo, #pinOverlay');
  }

  // 滚轮：按整页上下翻（左右翻页模式下兼容横向滚轮/触控板）
  function onReaderWheel(e) {
    if (state.pinned || state.view !== 'reader' || state.currentIndex == null) return;
    if (e.ctrlKey || e.metaKey || e.altKey) return;
    if (readerUiTarget(e.target)) return;
    var dx = e.deltaX || 0;
    var dy = e.deltaY || 0;
    if (e.deltaMode === 1) { dx *= 16; dy *= 16; }
    else if (e.deltaMode === 2) { dx *= window.innerWidth; dy *= window.innerHeight; }
    if (!isHorizontal() || Math.abs(dx) <= Math.abs(dy)) dx = 0;
    var delta = Math.abs(dx) > Math.abs(dy) ? dx : dy;
    if (!delta) return;
    e.preventDefault();
    var now = Date.now();
    if (now < wheelLockUntil) return;
    if (now - wheelLastAt > 200) wheelAcc = 0;
    wheelLastAt = now;
    wheelAcc += delta;
    if (Math.abs(wheelAcc) >= 60) {
      var dir = wheelAcc > 0 ? 1 : -1;
      wheelAcc = 0;
      wheelLockUntil = now + 420;
      turnPage(dir, true);
    }
  }

  // 点击分区（与手机一致，按宽度三等分）：左 1/3 上一页、右 1/3 下一页、中间 1/3 切换顶栏（按正文区宽度算，窄窗边栏不收挤压左区）
  function readerZone(e) {
    var left = 0;
    var w = window.innerWidth || 0;
    var main = document.querySelector('.main');
    if (main) {
      var mr = main.getBoundingClientRect();
      left = mr.left;
      w = mr.width;
    }
    var x = e.clientX;
    if (!(w > 0) || typeof x !== 'number') return 0;
    var r = (x - left) / w;
    if (r < 1 / 3) return -1;
    if (r > 2 / 3) return 1;
    return 0;
  }

  function onReaderTouchStart(e) {
    touchState.active = false;
    if (state.pinned || state.view !== 'reader' || state.currentIndex == null) return;
    if (!e.touches || e.touches.length !== 1) return;
    if (readerUiTarget(e.target)) return;
    var t = e.touches[0];
    touchState = { active: true, x: t.clientX, y: t.clientY, at: Date.now() };
  }

  function onReaderTouchMove(e) {
    if (!touchState.active) return;
    if (!e.touches || e.touches.length !== 1) { touchState.active = false; return; }
    // 触屏长按拖选时保留原生选区操作，不拦截移动
    if (window.getSelection && String(window.getSelection()).trim()) {
      touchState.active = false;
      return;
    }
    if (e.cancelable) e.preventDefault();
  }

  function onReaderTouchEnd(e) {
    if (!touchState.active) return;
    touchState.active = false;
    if (window.getSelection && String(window.getSelection()).trim()) return;
    var t = e.changedTouches && e.changedTouches[0];
    if (!t) return;
    var dx = t.clientX - touchState.x;
    var dy = t.clientY - touchState.y;
    if (Date.now() - touchState.at > 900) return;
    var ax = Math.abs(dx), ay = Math.abs(dy);
    if (Math.max(ax, ay) < 40) return;
    lastSwipeAt = Date.now();
    if (ax >= ay) {
      if (ax < 48) return;
      turnPage(dx < 0 ? 1 : -1, true);
    } else {
      turnPage(dy < 0 ? 1 : -1, true);
    }
  }

  // 可见区顶部（顶栏下缘）第一段即当前阅读位置：翻页、同步、恢复都以页首段为锚点
  function refOffset() {
    return window.scrollY + layout.top + pagePadY() + 1;
  }

  function currentParagraph() {
    var paragraphs = state.paragraphs;
    if (!paragraphs.length) return null;
    if (isHorizontal()) {
      // 横向分页：取当前列中最先出现的段首（未被前页截断的段），整列都在续排长段时退回续排段
      var cur = currentPage();
      var cols = hParagraphCols();
      var chosen = -1;
      for (var hi = 0; hi < paragraphs.length; hi++) {
        if (cols[hi].start === cur) { chosen = hi; break; }
        if (cols[hi].start > cur) break;
      }
      if (chosen < 0) {
        for (var hj = paragraphs.length - 1; hj >= 0; hj--) {
          if (cols[hj].start < cur && cols[hj].end >= cur) { chosen = hj; break; }
        }
      }
      if (chosen < 0) {
        chosen = paragraphs.length - 1;
        for (var hk = 0; hk < paragraphs.length; hk++) {
          if (cols[hk].end >= cur) { chosen = hk; break; }
        }
      }
      var hp = paragraphs[chosen];
      return { start: hp.start, index: chosen, num: hp.num, total: state.paraCount || paragraphs.length };
    }
    var refY = refOffset();
    var p0 = paragraphs[0];
    var idx = 0;
    for (var i = 0; i < paragraphs.length; i++) {
      var rect = paragraphs[i].el.getBoundingClientRect();
      var top = rect.top + window.scrollY;
      if (top <= refY) { p0 = paragraphs[i]; idx = i; }
      else break;
    }
    return { start: p0.start, index: idx, num: p0.num, total: state.paraCount || paragraphs.length };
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
    if (isHorizontal()) {
      var g = hPageGeo();
      if (!g) return;
      var col = Math.floor((paraCharRelX(chosen, chosen.start) + 1) / g.step);
      hGoto(col, false);
      return;
    }
    var rect = chosen.el.getBoundingClientRect();
    var topAbs = rect.top + window.scrollY;
    var y = Math.max(0, topAbs - layout.top - pagePadY());
    jumpScrollTo(y);
  }

  function jumpScrollTo(y) {
    if (isHorizontal()) {
      var g = hPageGeo();
      hAnimSeq++;
      hAnimUntil = 0;
      if (g) {
        g.rv.scrollLeft = 0;
        if (g.rv.scrollTop) g.rv.scrollTop = 0;
      }
      state.hPage = 0;
      state.suppressScroll = true;
      requestAnimationFrame(function () {
        requestAnimationFrame(function () { state.suppressScroll = false; });
      });
      return;
    }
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

  // 章节信息移入窗口标题栏（浏览器标签/独立窗口标题）：章节名 · 进度；页面内 #chapterInfo 由 CSS 隐藏
  function updateWindowTitle(title) {
    var meta = $('navInfo') ? ($('navInfo').textContent || '') : '';
    meta = meta.replace(/\s*\/\s*/g, '/');
    document.title = (title && meta) ? (title + ' · ' + meta) : (title || 'Web看书');
  }

  function updateNav() {
    var idx = upNavInfo();
    updatePagerButtons();
    var title = state.chapterTitle || (state.book && state.book.name) || '';
    $('topTitle').textContent = title;
    $('chapterInfoTitle').textContent = title;
    updateWindowTitle(title);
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
    var data = chapterCacheGet(index);
    if (!data) {
      state.currentIndex = null;
      state.chapterTitle = '';
      state.paragraphs = [];
      state.paraCount = 0;
      invalidatePages();
      $('chapterTitle').textContent = '加载中…';
      $('chapterBody').replaceChildren();
      updateNav();
      try {
        data = await api('/api/content?bookUrl=' + encodeURIComponent(state.book.bookUrl) + '&index=' + index);
        if (seq !== state.loadSeq) return false;
        chapterCachePut(data.index, data.title || '', data.content || '');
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
    state.currentIndex = data.index;
    state.chapterTitle = data.title || '';
    renderChapter(state.chapterTitle, data.content || '');
    showReader();
    jumpScrollTo(0);
    updateNav();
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
    schedulePreload(state.currentIndex);
    return true;
  }

  function stepChapter(delta) {
    var idx = chapterListIndex(state.currentIndex);
    if (idx < 0) return;
    var next = idx + delta;
    if (next < 0 || next >= state.chapters.length) return;
    detachAloudByUser();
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

  // 服务器按「读得更多」合并后返回生效进度；若手机更靠前，电脑对齐到手机位置。
  // 用户手动翻页/跳转后不再自动对齐（避免把手动位置拉回听书/手机进度），改由底栏「同步」显式同步。
  function applyServerProgress(progress) {
    if (state.aloudActive || state.aloudDetached || Date.now() < state.syncGuardUntil) return;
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
    keepPagerRightEdge();
    var padMask = $('pagePadMask');
    if (padMask) {
      padMask.hidden = !(state.view === 'reader' && prefs.pageMode !== 'horizontal'
        && (pagePadY() > 0 || layout.pager > 0));
      document.documentElement.style.setProperty('--pad-mask-top', layout.top + 'px');
      // 遮罩盖到视口底：底边实色块 = 上下边距 + 翻页条高度，翻页条半透明下不再透出邻页正文行
      document.documentElement.style.setProperty('--pad-mask-h', Math.max(0, window.innerHeight - layout.top) + 'px');
      document.documentElement.style.setProperty('--pad-mask-bottom', layout.pager + 'px');
    }
    updatePageBox();
    invalidatePages();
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
      // 落在段底边界（下一页首行正好是下一段段首）时交给下一段吸附，避免浮点误差把页首吸附到上一行
      if (docY < top + h - 0.5) {
        var snapped = top + Math.floor((docY - top) / lh + 1e-4) * lh;
        if (snapped > top + h - 1) snapped = top + h;
        return Math.max(0, snapped);
      }
    }
    return docY;
  }

  function scrollToDoc(docY) {
    var top = layout.top + pagePadY();
    var target = docY <= top ? top : snapToLine(docY);
    var y = Math.max(0, target - top);
    var max = Math.max(0, document.documentElement.scrollHeight - window.innerHeight);
    jumpScrollTo(Math.min(y, max));
  }

  // 上下边距（px）：每页正文顶部/底部留白，纵向分页、滚动定位与横向留白共用
  function pagePadY() {
    return Math.max(0, Math.round(Number(prefs.pagePaddingY) || 0));
  }

  // 一页的可用高度：视口扣掉顶栏、底部翻页条与上下边距
  function pageStep() {
    return Math.max(200, window.innerHeight - layout.top - layout.pager - pagePadY() * 2);
  }

  // 按整行切页：每页首行完整、页间不重不漏；返回每页首行的文档坐标（递增）
  // 首页需给章节标题留出高度，避免标题顶掉正文末行
  function pageStarts() {
    if (state.pageStarts) return state.pageStarts;
    if (isHorizontal()) {
      var count = hPageCount();
      var pages = [];
      for (var hp = 0; hp < count; hp++) pages.push(hp);
      state.pageStarts = pages;
      return pages;
    }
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
        var titleHeight = Math.max(0, rows[i] - layout.top - pagePadY());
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
    var desired = starts[starts.length - 1] - layout.top - pagePadY() + window.innerHeight;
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
    if (isHorizontal()) {
      var g = hPageGeo();
      var hp = paragraphAtPos(pos);
      if (!g || !hp) return 0;
      return hClampPage(Math.floor((paraCharRelX(hp, pos) + 1) / g.step));
    }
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
    if (isHorizontal()) return hCurrentPage();
    return pageIndexAtDocY(window.scrollY + layout.top + pagePadY());
  }

  function gotoPage(page) {
    var starts = pageStarts();
    if (!starts.length) return;
    if (isHorizontal()) {
      hGoto(page, true);
      return;
    }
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
    if (manual) detachAloudByUser();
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
      state.aloudDetached = true;
      state.aloudPage = -1;
      updateAloudBar();
      updateRightDock();
    }
  }

  // 用户主动翻页/跳转：即使此刻 /api/aloud 暂时回报未激活（游标过期等状态抖动），也记下脱离，避免状态恢复后被拉回朗读位置
  function detachAloudByUser() {
    if (state.aloudDetached && !state.aloudFollow) return;
    state.aloudDetached = true;
    state.aloudFollow = false;
    state.aloudPage = -1;
    updateAloudBar();
    updateRightDock();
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
    state.aloudDetached = false;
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

  // ---------- 底栏：轨道靠右对齐，按钮显隐只向左扩展，右缘保持不动 ----------
  function pagerTrack() {
    return document.querySelector('#pager .pager-track');
  }

  // 内容超出底栏宽度时滚到最右端，保证右侧主按钮可见、内容向左延伸；
  // 只在内容宽度变化（或强制）时对齐，避免用户手动横滑后被拉回
  var pagerLastScrollWidth = 0;
  function keepPagerRightEdge(force) {
    var pager = $('pager');
    if (!pager || pager.hidden) return;
    var width = pager.scrollWidth;
    if (width <= pager.clientWidth) { pagerLastScrollWidth = width; return; }
    if (!force && width === pagerLastScrollWidth) return;
    pagerLastScrollWidth = width;
    pager.scrollLeft = width;
  }

  function resetPagerAnchor() {
    keepPagerRightEdge(true);
  }

  // 包住会增删底栏按钮的 DOM 变更：变更后保持右缘对齐（只向左扩展）
  function preservePagerAnchor(mutate) {
    mutate();
    keepPagerRightEdge();
  }

  // 听书控制条：并入底部翻页条，与翻页按钮同一行；手机朗读中（含朗读别的书）常驻显示，停止/离开阅读视图后收起
  // 按钮：本页开始 / 原进度（脱离跟随时显示）/ 暂停|继续 / 停止；翻页按钮只翻页，不控制朗读
  function updateAloudBar() {
    preservePagerAnchor(syncAloudBar);
  }

  function syncAloudBar() {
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
    // 低频按钮（本页开始 / 原进度）仅在脱离跟随时出现；跟随中由朗读位置自动驱动翻页
    var extras = bar.querySelectorAll('.aloud-extra');
    var extraChanged = false;
    Array.prototype.forEach.call(extras, function (el) {
      if (el.hidden !== state.aloudFollow) {
        el.hidden = state.aloudFollow;
        extraChanged = true;
      }
    });
    if (extraChanged) measureLayout();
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
        state.aloudDetached = false;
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
      state.aloudDetached = false;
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
      if (data && data.active) {
        // 用户点「本页开始」即明确要求跟随本页朗读
        state.aloudDetached = false;
        state.aloudFollow = true;
        state.aloudPage = -1;
      }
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
      if (data && data.active) {
        // 用户点「听」即明确要求跟随朗读
        state.aloudDetached = false;
        state.aloudFollow = true;
        state.aloudPage = -1;
      }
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
      // 保留用户的手动脱离：状态短暂未激活后恢复，不能把手动翻到的页拉回朗读位置
      state.aloudFollow = !state.aloudDetached;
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
    var curPage = currentPage();
    if (!state.aloudFollow) {
      // 只有朗读读到用户停留的当前页才恢复跟随（不把手动位置拉回朗读位置，也不向前追赶）
      if (speakingPage === curPage) {
        state.aloudFollow = true;
        state.aloudDetached = false;
        state.aloudPage = speakingPage;
        updateAloudBar();
        updateRightDock();
      }
      return;
    }
    if (speakingPage < curPage) {
      // 朗读位置在当前页之前（如页面重排后页号前移）：不往回翻，转为脱离，等朗读追到当前页再跟随
      state.aloudFollow = false;
      state.aloudDetached = true;
      state.aloudPage = -1;
      updateAloudBar();
      updateRightDock();
      return;
    }
    if (speakingPage !== state.aloudPage || curPage !== speakingPage) {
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
    preservePagerAnchor(syncRightDock);
  }

  function syncRightDock() {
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
      state.marks = normalizeMarks(data.marks);
      updateRightDock();
    } catch (e) { /* 忽略位置刷新失败 */ }
  }

  function postSyncedProgress(chapterIndex, pos, title, expectedBookUrl) {
    if (!state.book) return;
    // 同步请求在途时切书：旧书位置不能以 force 写给新书
    if (expectedBookUrl && state.book.bookUrl !== expectedBookUrl) return;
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
          state.marks = normalizeMarks(state.marks);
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
    var bookUrl = state.book.bookUrl;
    var syncButtons = [$('btnPagerSync')].filter(function (b) { return !!b; });
    syncButtons.forEach(function (b) { b.disabled = true; });
    try {
      var data = await api('/api/marks?bookUrl=' + encodeURIComponent(bookUrl));
      if (!state.book || state.book.bookUrl !== bookUrl || !data) return;
      state.marks = normalizeMarks(data.marks);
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
      detachAloudByUser();
      if (targetIndex === state.currentIndex) {
        restoreScroll(targetPos);
        updateNav();
      } else {
        await loadChapter(targetIndex, targetPos, false, true, false, false);
        if (!state.book || state.book.bookUrl !== bookUrl || state.currentIndex !== targetIndex) return;
      }
      postSyncedProgress(targetIndex, targetPos, targetTitle, bookUrl);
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

  var STEP_PREFS = {
    fontSize: { delta: 1, min: 14, max: 32 },
    lineHeight: { delta: 0.1, min: 1.4, max: 2.8, decimals: 2 },
    pageWidth: { delta: 20, min: 560, max: 1100 },
    pagePaddingY: { delta: 4, min: 0, max: 120 },
    brightness: { delta: 5, min: 50, max: 100 }
  };
  function stepPref(key, sign) {
    var cfg = STEP_PREFS[key];
    if (!cfg) return;
    var value = clampNumber(prefs[key] + cfg.delta * sign, cfg.min, cfg.max, DEFAULT_PREFS[key]);
    value = cfg.decimals ? Math.round(value * 100) / 100 : Math.round(value);
    updatePrefs(function () { prefs[key] = value; if (key === 'brightness') prefs.brightnessTouched = true; }, key === 'brightness' ? { keepScroll: true } : null);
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

  var mainReloadTimer = 0;

  function reloadMainAfterPin() {
    // 重载有 200ms 延迟，若退出置顶时 pagehide 与 exitPin 先后各触发一次则只保留首次
    if (mainReloadTimer) return;
    // 记住当前书，主窗口重载后自动回到该书最新进度
    try {
      if (state.book) localStorage.setItem('readerweb_resume_after_pin', state.book.bookUrl);
    } catch (e) {}
    mainReloadTimer = setTimeout(function () { location.reload(); }, 200);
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
      // 失败前可能已清掉轮询：恢复，避免朗读高亮/进度/配色/偏好同步停摆到刷新
      if (!state.pollTimer) pollProgress();
      toast((e && e.message) || '无法锁定到屏幕');
    } finally {
      if (btn) btn.disabled = false;
    }
  }

  // 独立阅读窗口（popup 或 Chrome 应用窗口）把当前窗口大小报给后台记住；普通标签页、置顶画中画 iframe 不处理
  function reportReaderWindowBounds() {
    try {
      if (window.top !== window) return;
      if (typeof chrome === 'undefined' || !chrome.runtime || !chrome.runtime.id || !chrome.windows) return;
      if (new URLSearchParams(location.search || '').get('pip') === '1') return;
      chrome.windows.getCurrent(function (win) {
        if (!win) return;
        var kind = '';
        if (win.type === 'popup') kind = 'popup';
        else if (win.type === 'app' || (window.matchMedia && window.matchMedia('(display-mode: standalone)').matches)) kind = 'app';
        if (!kind) return;
        try {
          chrome.runtime.sendMessage({
            type: 'reader-window',
            kind: kind,
            windowId: win.id,
            width: win.width,
            height: win.height,
            state: win.state
          }, function () { void chrome.runtime.lastError; });
        } catch (e) { /* 后台不可用 */ }
      });
    } catch (e) { /* 非扩展页面 */ }
  }

  // 应用窗口（开始菜单/桌面快捷方式打开 reader.html）由 Chrome 创建，后台无法指定初始尺寸，这里读取记忆尺寸自行 resizeTo
  function restoreAppWindowSize() {
    return new Promise(function (resolve) {
      try {
        if (window.top !== window) { resolve(); return; }
        if (typeof chrome === 'undefined' || !chrome.storage || !chrome.storage.local) { resolve(); return; }
        if (new URLSearchParams(location.search || '').get('pip') === '1') { resolve(); return; }
        var standalone = window.matchMedia && window.matchMedia('(display-mode: standalone)').matches;
        chrome.windows.getCurrent(function (win) {
          var isApp = win && (win.type === 'app' || (win.type !== 'popup' && standalone));
          if (!isApp) { resolve(); return; }
          chrome.storage.local.get('reader_window_size', function (res) {
            try {
              var s = res && res.reader_window_size;
              if (s && typeof s.width === 'number' && typeof s.height === 'number' && isFinite(s.width) && isFinite(s.height)) {
                var w = Math.max(420, Math.round(s.width));
                var h = Math.max(360, Math.round(s.height));
                if (Math.abs(window.outerWidth - w) > 4 || Math.abs(window.outerHeight - h) > 4) {
                  window.resizeTo(w, h);
                }
              }
            } catch (e) { /* 忽略 */ }
            resolve();
          });
        });
      } catch (e) { resolve(); }
    });
  }

  function bindEvents() {
    // 窄窗口默认折叠侧栏，避免底栏（left: var(--sidebar-w)）被挤窄到辅助行按钮不可达；用户仍可手动展开
    if (window.innerWidth <= 600) document.body.classList.add('sidebar-collapsed');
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
      $('serverInput').value = displayServer(s);
      if (serverList.indexOf(s) < 0) serverList.push(s);
      await saveServerList();
      serverUrl = s;
      var store = {};
      store[KEY_SERVER] = serverUrl;
      await storageSet(store);
      setConn(false);
      renderServerList();
      refreshServerStatus();
      if (!token) {
        showLogin('');
        return;
      }
      await loadBooks();
      if ($('loginOverlay').hidden) toast('已切换到 ' + displayServer(serverUrl));
    });

    $('serverList').addEventListener('click', function (e) {
      var del = e.target.closest ? e.target.closest('.server-del') : null;
      if (del) { removeServer(del.dataset.url); return; }
      var btn = e.target.closest ? e.target.closest('.server-url') : null;
      if (!btn) return;
      var item = btn.closest('.server-item');
      if (item) switchServer(item.dataset.url);
    });

    $('btnPrevChapter').addEventListener('click', function () { stepChapter(-1); });
    $('btnNextChapter').addEventListener('click', function () { stepChapter(1); });
    $('btnPageMode').addEventListener('click', function () {
      var mode = prefs.pageMode === 'horizontal' ? 'vertical' : 'horizontal';
      updatePrefs(function () { prefs.pageMode = mode; });
    });
    $('btnPagerSync').addEventListener('click', function () { syncToPhoneMark(); });
    $('btnPin').addEventListener('click', function () { lockToScreen(); });
    $('btnUnpin').addEventListener('click', function () { exitPin(); });
    $('aloudBack').addEventListener('click', function () { backToAloudPosition(); });
    $('aloudHere').addEventListener('click', function () { readAloudFromHere(); });
    $('aloudToggle').addEventListener('click', function () { controlAloud('toggle'); });
    $('aloudStop').addEventListener('click', function () { controlAloud('stop'); });
    $('btnPagerListen').addEventListener('click', function () { startAloudHere(); });
  // 专注模式顶栏默认隐藏；点击正文左/右区域翻页，中间区域切换顶栏显示（朗读控制条在朗读中常驻）
  document.addEventListener('click', function (e) {
    if (state.view !== 'reader') return;
    var target = e.target;
    if (!target || !target.closest) return;
    if (readerUiTarget(target)) return;
    if (consumeSelClickGuard()) return;
    if (window.getSelection && String(window.getSelection()).trim()) return;
    if (Date.now() - lastSwipeAt < 400) return;
    if (closeOpenPanels()) return;
    var zone = readerZone(e);
    if (zone < 0) { turnPage(-1, true); return; }
    if (zone > 0) { turnPage(1, true); return; }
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
    $('pageModeChips').addEventListener('click', function (e) {
      var btn = e.target.closest ? e.target.closest('.chip') : null;
      if (!btn) return;
      var mode = btn.dataset.pageMode;
      if (mode !== 'vertical' && mode !== 'horizontal') return;
      if (prefs.pageMode === mode) return;
      updatePrefs(function () { prefs.pageMode = mode; });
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
    $('pagePaddingRange').addEventListener('input', function () {
      var value = Math.round(clampNumber(this.value, 0, 120, DEFAULT_PREFS.pagePaddingY));
      updatePrefs(function () { prefs.pagePaddingY = value; });
    });
    $('brightnessRange').addEventListener('input', function () {
      var value = Math.round(clampNumber(this.value, 50, 100, DEFAULT_PREFS.brightness));
      updatePrefs(function () { prefs.brightness = value; prefs.brightnessTouched = true; });
    });
    $('fontSizeMinus').addEventListener('click', function () { stepPref('fontSize', -1); });
    $('fontSizePlus').addEventListener('click', function () { stepPref('fontSize', 1); });
    $('lineHeightMinus').addEventListener('click', function () { stepPref('lineHeight', -1); });
    $('lineHeightPlus').addEventListener('click', function () { stepPref('lineHeight', 1); });
    $('pageWidthMinus').addEventListener('click', function () { stepPref('pageWidth', -1); });
    $('pageWidthPlus').addEventListener('click', function () { stepPref('pageWidth', 1); });
    $('pagePaddingMinus').addEventListener('click', function () { stepPref('pagePaddingY', -1); });
    $('pagePaddingPlus').addEventListener('click', function () { stepPref('pagePaddingY', 1); });
    $('brightnessMinus').addEventListener('click', function () { stepPref('brightness', -1); });
    $('brightnessPlus').addEventListener('click', function () { stepPref('brightness', 1); });
    $('btnResetPrefs').addEventListener('click', function () {
      updatePrefs(function () {
        prefs.theme = DEFAULT_PREFS.theme;
        prefs.font = DEFAULT_PREFS.font;
        prefs.fontSize = DEFAULT_PREFS.fontSize;
        prefs.lineHeight = DEFAULT_PREFS.lineHeight;
        prefs.pageWidth = DEFAULT_PREFS.pageWidth;
        prefs.pagePaddingY = DEFAULT_PREFS.pagePaddingY;
        prefs.brightness = DEFAULT_PREFS.brightness;
        prefs.brightnessTouched = false;
        prefs.customBg = DEFAULT_PREFS.customBg;
        prefs.customFg = DEFAULT_PREFS.customFg;
        prefs.customAccent = DEFAULT_PREFS.customAccent;
      });
      syncPhoneStyle();
    });

    window.addEventListener('resize', function () {
      clearTimeout(resizeTimer);
      resizeTimer = setTimeout(function () {
        reportReaderWindowBounds();
        var anchor = state.view === 'reader' && state.currentIndex != null ? currentCharPos() : null;
        resetPagerAnchor();
        measureLayout();
        updateRightDock();
        refreshSelectionBar();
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
      detachAloudByUser();
      upNavInfo();
      updatePagerButtons();
      scheduleRightDockUpdate();
      scheduleSave(1200);
      scheduleAloudFollowCheck();
      refreshSelectionBar();
    }, { passive: true });

    window.addEventListener('wheel', onReaderWheel, { passive: false });
    document.addEventListener('touchstart', onReaderTouchStart, { passive: true });
    document.addEventListener('touchmove', onReaderTouchMove, { passive: false });
    document.addEventListener('touchend', onReaderTouchEnd, { passive: true });
    document.addEventListener('touchcancel', function () { touchState.active = false; }, { passive: true });

    window.addEventListener('pagehide', function () {
      reportReaderWindowBounds();
      if (state.view === 'reader') flushProgress(true);
    });
    document.addEventListener('visibilitychange', function () {
      if (document.visibilityState === 'hidden' && state.view === 'reader') flushProgress(true);
      else if (document.visibilityState === 'visible') { syncPhoneStyle(); syncPrefsFromServer(); }
    });

    document.addEventListener('keydown', function (e) {
      if (state.pinned || !$('loginOverlay').hidden) return;
      if (e.key === 'Escape' && !$('ruleDialog').hidden) {
        closeRuleDialog();
        return;
      }
      if (e.key === 'Tab' && anyPanelOpen()) {
        trapPanelTab(e);
        return;
      }
      if (e.key === 'Escape' && anyPanelOpen()) {
        closeOpenPanels();
        return;
      }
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
        if (document.body.classList.contains('focus-mode')) setFocusMode(false);
      }
    });
    bindReplaceFeature();
    bindSearchAndAiFeature();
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
    await restoreAppWindowSize();
    measureLayout();
    bindEvents();
    reportReaderWindowBounds();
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
    var data = await storageGet([KEY_SERVER, KEY_TOKEN, KEY_SERVERS]);
    serverUrl = normalizeServer(data[KEY_SERVER] || '');
    token = (data[KEY_TOKEN] || '').trim();
    serverList = normalizeServerList(data[KEY_SERVERS]);
    if (serverUrl && serverList.indexOf(serverUrl) < 0) serverList.unshift(serverUrl);
    if (!serverUrl && serverList.length) {
      serverUrl = serverList[0];
      var initStore = {};
      initStore[KEY_SERVER] = serverUrl;
      await storageSet(initStore);
    }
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
