(function () {
  'use strict';

  var KEY_SERVER = 'readerweb_server';
  var KEY_TOKEN = 'readerweb_token';
  var $ = function (id) { return document.getElementById(id); };

  var savedServer = '';
  var savedToken = '';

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
        chrome.storage.local.get(keys, function (res) { resolve(res || {}); });
      } catch (e) {
        resolve({});
      }
    });
  }

  function storageSet(obj) {
    return new Promise(function (resolve) {
      try {
        chrome.storage.local.set(obj, function () { resolve(); });
      } catch (e) {
        resolve();
      }
    });
  }

  function setStatus(text, kind) {
    var el = $('status');
    el.textContent = text || '';
    el.hidden = !text;
    el.className = 'status' + (kind ? ' ' + kind : '');
  }

  async function request(base, path, options, token) {
    options = options || {};
    var headers = Object.assign({}, options.headers || {});
    if (options.body && !headers['Content-Type']) headers['Content-Type'] = 'application/json';
    if (token) headers['Authorization'] = 'Bearer ' + token;
    var resp;
    try {
      resp = await fetch(base + path, Object.assign({}, options, { headers: headers }));
    } catch (e) {
      throw new Error('无法连接手机服务，请检查地址与局域网');
    }
    var data = null;
    try { data = await resp.json(); } catch (e) { /* 非 JSON */ }
    if (resp.status === 401) {
      var err = new Error((data && data.error) || 'unauthorized');
      err.status = 401;
      throw err;
    }
    if (!resp.ok) {
      throw new Error((data && data.error) || ('HTTP ' + resp.status));
    }
    return data;
  }

  function showOpen(server) {
    $('open').hidden = false;
    setStatus('已连接：' + server.replace(/^https?:\/\//, ''), 'ok');
  }

  async function connect() {
    var server = normalizeServer($('server').value);
    if (!server) {
      setStatus('请输入手机地址，例如 192.168.1.5:11222', 'error');
      return;
    }
    var password = $('password').value.trim();
    if (!password && !savedToken) {
      setStatus('请输入手机 Web看书 页面上的 4 位访问密码', 'error');
      return;
    }
    $('connect').disabled = true;
    try {
      var token = savedToken;
      if (password) {
        var auth = await request(server, '/api/auth', {
          method: 'POST',
          body: JSON.stringify({ password: password })
        });
        if (!auth || !auth.token) {
          throw new Error('手机端版本过旧，请先更新手机上的 legado');
        }
        token = auth.token;
      }
      var books = await request(server, '/api/books', {}, token);
      savedServer = server;
      savedToken = token;
      await storageSet({ readerweb_server: server, readerweb_token: token });
      $('password').value = '';
      var count = (books && books.books && books.books.length) || 0;
      $('open').hidden = false;
      setStatus('已连接：' + server.replace(/^https?:\/\//, '') + '（书架 ' + count + ' 本）', 'ok');
    } catch (e) {
      var msg = e.message || '连接失败';
      if (e.status === 401) msg = password ? '密码错误' : '登录已失效，请输入访问密码';
      setStatus(msg, 'error');
    } finally {
      $('connect').disabled = false;
    }
  }

  // 后台不可用时的退化开窗：沿用上次记住的窗口大小
  function createFallbackWindow() {
    try {
      chrome.storage.local.get('reader_window_size', function (res) {
        var s = res && res.reader_window_size;
        var width = 1280;
        var height = 900;
        if (s && typeof s.width === 'number' && typeof s.height === 'number'
            && isFinite(s.width) && isFinite(s.height)) {
          width = Math.max(420, Math.round(s.width));
          height = Math.max(360, Math.round(s.height));
        }
        chrome.windows.create({ url: chrome.runtime.getURL('reader.html'), type: 'popup', width: width, height: height });
        window.close();
      });
    } catch (e) {
      chrome.windows.create({ url: chrome.runtime.getURL('reader.html'), type: 'popup', width: 1280, height: 900 });
      window.close();
    }
  }

  function openReader() {
    // 优先让后台在独立窗口打开并复用；后台不可用时退回新窗口
    try {
      chrome.runtime.sendMessage({ type: 'open-reader' }, function () {
        if (chrome.runtime.lastError) {
          createFallbackWindow();
          return;
        }
        window.close();
      });
    } catch (e) {
      chrome.tabs.create({ url: chrome.runtime.getURL('reader.html') });
      window.close();
    }
  }

  async function init() {
    var data = await storageGet([KEY_SERVER, KEY_TOKEN]);
    savedServer = normalizeServer(data[KEY_SERVER] || '');
    savedToken = (data[KEY_TOKEN] || '').trim();
    if (savedServer) {
      $('server').value = savedServer.replace(/^https?:\/\//, '');
    }
    $('open').hidden = false;
    if (savedServer && savedToken) {
      showOpen(savedServer);
    } else if (!savedServer) {
      $('server').focus();
    } else {
      $('password').focus();
    }
    $('connect').addEventListener('click', connect);
    $('open').addEventListener('click', openReader);
    $('password').addEventListener('keydown', function (e) {
      if (e.key === 'Enter') connect();
    });
    $('server').addEventListener('keydown', function (e) {
      if (e.key === 'Enter') $('password').focus();
    });
  }

  init();
})();
