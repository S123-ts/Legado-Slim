// 后台：把阅读器作为独立窗口打开（类似应用窗口：无标签栏、无地址栏），重复打开时复用并前置
// MV3 的 Service Worker 空闲会被回收，窗口 id 存在 storage.session 里避免丢失后重复开窗
var KEY_WINDOW = 'reader_window_id';
var readerWindowId = null;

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
  chrome.windows.create({ url: url, type: 'popup', width: 1280, height: 900 }, function (win) {
    if (win && win.id != null) saveWindowId(win.id);
    if (done) done({ ok: !!win });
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

chrome.windows.onRemoved.addListener(function (id) {
  if (id === readerWindowId) saveWindowId(null);
});

chrome.runtime.onMessage.addListener(function (msg, sender, sendResponse) {
  if (!msg || msg.type !== 'open-reader') return false;
  focusOrCreate(sendResponse);
  return true;
});
