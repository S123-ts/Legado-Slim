// 后台：把阅读器作为独立窗口打开（类似应用窗口：无标签栏、无地址栏），重复打开时复用并前置
// MV3 的 Service Worker 空闲会被回收，窗口 id 存在 storage.session 里避免丢失后重复开窗
var KEY_WINDOW = 'reader_window_id';
// 记住阅读窗口大小（storage.local 跨浏览器重启保留，下次开窗沿用上次普通态尺寸）
var KEY_SIZE = 'reader_window_size';
var DEFAULT_WIDTH = 1280;
var DEFAULT_HEIGHT = 900;
var MIN_WIDTH = 420;
var MIN_HEIGHT = 360;
var readerWindowId = null;
var sizeTimer = null;
var pendingSize = null;

function loadSize(done) {
  var fallback = { width: DEFAULT_WIDTH, height: DEFAULT_HEIGHT };
  try {
    chrome.storage.local.get(KEY_SIZE, function (res) {
      var s = res && res[KEY_SIZE];
      if (s && typeof s.width === 'number' && typeof s.height === 'number'
          && isFinite(s.width) && isFinite(s.height)) {
        done({
          width: Math.max(MIN_WIDTH, Math.round(s.width)),
          height: Math.max(MIN_HEIGHT, Math.round(s.height))
        });
      } else {
        done(fallback);
      }
    });
  } catch (e) {
    done(fallback);
  }
}

function flushSize() {
  if (sizeTimer != null) { clearTimeout(sizeTimer); sizeTimer = null; }
  if (!pendingSize) return;
  var size = pendingSize;
  pendingSize = null;
  try {
    var data = {};
    data[KEY_SIZE] = size;
    chrome.storage.local.set(data);
  } catch (e) { /* 忽略 */ }
}

function rememberSize(win) {
  if (!win || win.state !== 'normal') return;
  if (typeof win.width !== 'number' || typeof win.height !== 'number') return;
  if (!isFinite(win.width) || !isFinite(win.height)) return;
  if (win.width < MIN_WIDTH || win.height < MIN_HEIGHT) return;
  pendingSize = { width: Math.round(win.width), height: Math.round(win.height) };
  if (sizeTimer != null) clearTimeout(sizeTimer);
  sizeTimer = setTimeout(flushSize, 400);
}

function saveWindowId(id) {
  readerWindowId = id;
  try {
    if (id == null) chrome.storage.session.remove(KEY_WINDOW);
    else chrome.storage.session.set({ reader_window_id: id });
  } catch (e) { /* 旧版 Chrome 无 storage.session，忽略 */ }
}

function loadWindowId(done) {
  if (readerWindowId != null) { done(readerWindowId); return; }
  try {
    chrome.storage.session.get(KEY_WINDOW, function (res) {
      var id = res && res[KEY_WINDOW];
      readerWindowId = (typeof id === 'number') ? id : null;
      done(readerWindowId);
    });
  } catch (e) {
    done(null);
  }
}

function createReaderWindow(done) {
  var url = chrome.runtime.getURL('reader.html');
  loadSize(function (size) {
    chrome.windows.create({ url: url, type: 'popup', width: size.width, height: size.height }, function (win) {
      if (win && win.id != null) saveWindowId(win.id);
      if (done) done({ ok: !!win });
    });
  });
}

function focusOrCreate(done) {
  loadWindowId(function (id) {
    if (id == null) { createReaderWindow(done); return; }
    chrome.windows.get(id, function (win) {
      if (chrome.runtime.lastError || !win) {
        saveWindowId(null);
        createReaderWindow(done);
        return;
      }
      // 最小化时先还原再聚焦
      var update = { focused: true };
      if (win.state === 'minimized') update.state = 'normal';
      chrome.windows.update(id, update, function () {
        if (chrome.runtime.lastError) { saveWindowId(null); createReaderWindow(done); return; }
        if (done) done({ ok: true });
      });
    });
  });
}

chrome.windows.onBoundsChanged.addListener(function (win) {
  if (!win || win.state !== 'normal') return;
  if (win.id === readerWindowId) { rememberSize(win); return; }
  // SW 刚被唤醒时内存 id 可能还没恢复，从 session 取一次
  if (readerWindowId != null) return;
  loadWindowId(function (id) { if (id === win.id) rememberSize(win); });
});

chrome.windows.onRemoved.addListener(function (id) {
  if (id === readerWindowId) { flushSize(); saveWindowId(null); }
});

chrome.runtime.onMessage.addListener(function (msg, sender, sendResponse) {
  if (!msg || msg.type !== 'open-reader') return false;
  focusOrCreate(sendResponse);
  return true;
});
