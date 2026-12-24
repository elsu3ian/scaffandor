// Scaffandor's Tampermonkey 5.x compatible userscript runtime. Wrapped per script; returns nothing to the page.
var __sfboot = function (cfg, main) {
  // Captured now, before any page code can run, so the token never reaches the page
  var bridgeCall = window.__scraffoldGM ? window.__scraffoldGM.call.bind(window.__scraffoldGM) : null;
  var token = cfg.token;
  var call = function (op, args) {
    return bridgeCall ? bridgeCall(token, op, JSON.stringify(args || [])) : null;
  };
  // Commands belong to the page that registered them
  if (window.top === window.self) call('menuReset');

  var url = location.href;
  var hits = function (r) { return new RegExp(r, 'i').test(url); };
  if (!cfg.includes.some(hits) || cfg.excludes.some(hits)) return;
  var isTop = window.top === window.self;
  if (cfg.noframes && !isTop) return;

  var granted = function (name) {
    if (cfg.grants.indexOf(name) !== -1 || cfg.grants.indexOf(name.replace('GM_', 'GM.')) !== -1) return true;
    if (name === 'GM_xmlhttpRequest' && cfg.grants.indexOf('GM.xmlHttpRequest') !== -1) return true;
    if (name === 'GM_getResourceURL' && cfg.grants.indexOf('GM.getResourceUrl') !== -1) return true;
    return false;
  };

  var formatArgs = function (list) {
    return [].slice.call(list).map(function (item) {
      if (item instanceof Error) return item.stack || (item.name + ': ' + item.message);
      if (typeof item === 'string') return item;
      try { return JSON.stringify(item); } catch (_) { return String(item); }
    }).join(' ');
  };

  var reportLog = function (level, text) {
    try { call('log', [level, String(text || '').slice(0, 2000)]); } catch (_) {}
  };

  var listeners = {};
  var listenerId = 0;
  var menuHandlers = {};
  var menuIdsByKey = {};
  var menuId = 0;
  var requests = {};
  var requestId = 0;
  var downloads = {};
  var downloadId = 0;

  Object.defineProperty(window, cfg.callback, {
    enumerable: false,
    value: function (kind, id, payload) {
      if (kind === 'menu') {
        if (menuHandlers[id]) {
          try { menuHandlers[id](); } catch (e) {
            console.error('[Scaffandor] ' + cfg.info.script.name, e);
            reportLog('error', formatArgs([e]));
          }
        }
      } else if (kind === 'xhr') {
        finishRequest(id, payload);
      } else if (kind === 'download') {
        finishDownload(id, payload);
      }
    }
  });

  var api = {};

  var readValue = function (key, fallback) {
    var raw = call('getValue', [String(key)]);
    if (raw === null || raw === undefined) return fallback;
    try { return JSON.parse(raw); } catch (e) { return fallback; }
  };
  api.GM_getValue = readValue;
  api.GM_setValue = function (key, value) {
    var k = String(key);
    var old = readValue(k);
    call('setValue', [k, JSON.stringify(value === undefined ? null : value)]);
    notify(k, old, value);
  };
  api.GM_deleteValue = function (key) {
    var k = String(key);
    var old = readValue(k);
    call('deleteValue', [k]);
    notify(k, old, undefined);
  };
  api.GM_listValues = function () {
    try { return JSON.parse(call('listValues') || '[]'); } catch (e) { return []; }
  };

  // Tampermonkey 5.3+ batch storage APIs
  api.GM_getValues = function (keysOrDefaults) {
    var result = {};
    if (Array.isArray(keysOrDefaults)) {
      var rawArr = call('getValues', [keysOrDefaults.map(String)]);
      var mapArr = {};
      try { mapArr = JSON.parse(rawArr || '{}'); } catch (_) {}
      keysOrDefaults.forEach(function (k) {
        var key = String(k);
        if (Object.prototype.hasOwnProperty.call(mapArr, key)) {
          try { result[key] = JSON.parse(mapArr[key]); } catch (_) {}
        }
      });
    } else if (keysOrDefaults && typeof keysOrDefaults === 'object') {
      var keys = Object.keys(keysOrDefaults);
      var rawObj = call('getValues', [keys]);
      var mapObj = {};
      try { mapObj = JSON.parse(rawObj || '{}'); } catch (_) {}
      keys.forEach(function (key) {
        if (Object.prototype.hasOwnProperty.call(mapObj, key)) {
          try { result[key] = JSON.parse(mapObj[key]); } catch (_) { result[key] = keysOrDefaults[key]; }
        } else {
          result[key] = keysOrDefaults[key];
        }
      });
    }
    return result;
  };
  api.GM_setValues = function (values) {
    if (!values || typeof values !== 'object') return;
    var keys = Object.keys(values);
    var encoded = {};
    var prev = {};
    var trackPrev = Object.keys(listeners).length > 0 && granted('GM_getValue');
    keys.forEach(function (k) {
      if (trackPrev) prev[k] = readValue(k);
      encoded[k] = JSON.stringify(values[k] === undefined ? null : values[k]);
    });
    call('setValues', [encoded]);
    if (trackPrev) keys.forEach(function (k) { notify(k, prev[k], values[k]); });
  };
  api.GM_deleteValues = function (keys) {
    if (!Array.isArray(keys)) return;
    var strKeys = keys.map(String);
    var prev = {};
    var trackPrev = Object.keys(listeners).length > 0 && granted('GM_getValue');
    if (trackPrev) strKeys.forEach(function (k) { prev[k] = readValue(k); });
    call('deleteValues', [strKeys]);
    if (trackPrev) strKeys.forEach(function (k) { notify(k, prev[k], undefined); });
  };

  var notify = function (key, oldValue, newValue) {
    Object.keys(listeners).forEach(function (id) {
      if (listeners[id].key === key) {
        try { listeners[id].fn(key, oldValue, newValue, false); } catch (e) {
          console.error(e);
          reportLog('error', formatArgs([e]));
        }
      }
    });
  };
  api.GM_addValueChangeListener = function (key, fn) {
    var id = ++listenerId;
    listeners[id] = { key: String(key), fn: fn };
    return id;
  };
  api.GM_removeValueChangeListener = function (id) { delete listeners[id]; };

  api.GM_addStyle = function (css) {
    var style = document.createElement('style');
    style.textContent = css;
    (document.head || document.documentElement).appendChild(style);
    return style;
  };
  api.GM_addElement = function (parent, tag, attributes) {
    if (typeof parent === 'string') { attributes = tag; tag = parent; parent = null; }
    var element = document.createElement(tag);
    Object.keys(attributes || {}).forEach(function (name) {
      if (name === 'textContent') element.textContent = attributes[name];
      else element.setAttribute(name, attributes[name]);
    });
    (parent || document.head || document.documentElement).appendChild(element);
    return element;
  };
  api.GM_log = function () {
    console.log.apply(console, ['[' + cfg.info.script.name + ']'].concat([].slice.call(arguments)));
    reportLog('log', formatArgs(arguments));
  };

  api.GM_getResourceText = function (name) { return call('resourceText', [String(name)]); };
  api.GM_getResourceURL = function (name) { return call('resourceUrl', [String(name)]); };
  api.GM_openInTab = function (target) {
    call('openInTab', [String(target)]);
    return { close: function () {}, closed: false, onclose: null };
  };
  api.GM_setClipboard = function (text) { call('setClipboard', [String(text)]); };
  api.GM_notification = function (details, title) {
    var text = typeof details === 'string' ? details : (details && details.text) || '';
    var heading = typeof details === 'string' ? title : details && details.title;
    call('notification', [heading ? heading + ': ' + text : text]);
  };

  var finishDownload = function (id, payload) {
    var entry = downloads[id];
    if (!entry) return;
    delete downloads[id];
    var info = {};
    try { info = JSON.parse(payload || '{}'); } catch (_) {}
    if (info.ok) {
      if (typeof entry.onload === 'function') {
        try { entry.onload(info); } catch (e) { reportLog('error', formatArgs([e])); }
      }
    } else if (typeof entry.onerror === 'function') {
      try { entry.onerror(info); } catch (e) { reportLog('error', formatArgs([e])); }
    }
  };
  api.GM_download = function (details, name) {
    var isObj = details && typeof details === 'object';
    var target = isObj ? details.url : details;
    var file = isObj ? details.name : name;
    var id = ++downloadId;
    if (isObj && (typeof details.onload === 'function' || typeof details.onerror === 'function')) {
      downloads[id] = details;
    }
    call('download', [String(target || ''), String(file || ''), id]);
    return { abort: function () { delete downloads[id]; } };
  };

  api.GM_registerMenuCommand = function (caption, handler, options) {
    if (!isTop) return 0;
    var customKey = (options && typeof options === 'object' && options.id !== undefined) ? String(options.id) : null;
    var id = (customKey && menuIdsByKey[customKey]) ? menuIdsByKey[customKey] : ++menuId;
    if (customKey) menuIdsByKey[customKey] = id;
    menuHandlers[id] = handler;
    call('menuAdd', [id, String(caption), cfg.callback]);
    return customKey || id;
  };
  api.GM_unregisterMenuCommand = function (idOrKey) {
    var id = menuIdsByKey[String(idOrKey)] || Number(idOrKey);
    if (!id) return;
    delete menuHandlers[id];
    if (menuIdsByKey[String(idOrKey)]) delete menuIdsByKey[String(idOrKey)];
    call('menuRemove', [id]);
  };

  var fire = function (details, name, response) {
    if (typeof details[name] === 'function') {
      try { details[name](response); } catch (e) {
        console.error(e);
        reportLog('error', formatArgs([e]));
      }
    }
  };
  var serializeBody = function (data) {
    if (data === undefined || data === null) return { body: null, contentType: null };
    if (typeof data === 'string') return { body: data, contentType: null };
    if (typeof URLSearchParams !== 'undefined' && data instanceof URLSearchParams) {
      return { body: data.toString(), contentType: 'application/x-www-form-urlencoded;charset=UTF-8' };
    }
    if (typeof FormData !== 'undefined' && data instanceof FormData) {
      var params = new URLSearchParams();
      data.forEach(function (v, k) { if (typeof v === 'string') params.append(k, v); });
      return { body: params.toString(), contentType: 'application/x-www-form-urlencoded;charset=UTF-8' };
    }
    return { body: String(data), contentType: null };
  };
  var finishRequest = function (id, payload) {
    var entry = requests[id];
    if (!entry) return;
    delete requests[id];
    var details = entry.details;
    var response = JSON.parse(payload);
    var type = details.responseType;
    if (response.bodyBase64 !== undefined) {
      var binary = atob(response.bodyBase64);
      var bytes = new Uint8Array(binary.length);
      for (var i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
      var mime = details.overrideMimeType || 'application/octet-stream';
      response.response = type === 'blob' ? new Blob([bytes], { type: mime }) : bytes.buffer;
      delete response.bodyBase64;
    } else {
      response.response = response.responseText;
      if (type === 'json') {
        try { response.response = JSON.parse(response.responseText); } catch (e) { response.response = null; }
      } else if (type === 'document' && typeof DOMParser !== 'undefined') {
        try {
          var docType = (details.overrideMimeType && details.overrideMimeType.indexOf('xml') !== -1) ? 'application/xml' : 'text/html';
          response.response = new DOMParser().parseFromString(response.responseText, docType);
          response.responseXML = response.response;
        } catch (e) { response.response = null; }
      }
    }
    response.readyState = 4;
    fire(details, 'onreadystatechange', response);
    if (response.kind === 'load') {
      fire(details, 'onload', response);
      fire(details, 'onloadend', response);
      if (entry.resolve) entry.resolve(response);
    } else if (response.kind === 'abort') {
      fire(details, 'onabort', response);
      fire(details, 'onloadend', response);
      if (entry.reject) entry.reject(response);
    } else if (response.kind === 'timeout') {
      fire(details, 'ontimeout', response);
      fire(details, 'onloadend', response);
      if (entry.reject) entry.reject(response);
    } else {
      fire(details, 'onerror', response);
      fire(details, 'onloadend', response);
      if (entry.reject) entry.reject(response);
    }
  };
  var startXhr = function (details, resolve, reject) {
    var id = ++requestId;
    requests[id] = { details: details || {}, resolve: resolve, reject: reject };
    var serialized = serializeBody(details.data);
    var headers = Object.assign({}, details.headers || {});
    if (serialized.contentType && !Object.keys(headers).some(function (k) { return k.toLowerCase() === 'content-type'; })) {
      headers['Content-Type'] = serialized.contentType;
    }
    call('xhr', [id, cfg.callback, JSON.stringify({
      method: details.method || 'GET',
      url: new URL(details.url, location.href).href,
      headers: headers,
      data: serialized.body,
      binary: details.responseType === 'blob' || details.responseType === 'arraybuffer',
      anonymous: !!details.anonymous,
      timeout: details.timeout || 0
    })]);
    return function () {
      var active = requests[id];
      if (!active) return;
      delete requests[id];
      call('xhrAbort', [id]);
      var aborted = { readyState: 4, status: 0, statusText: '', responseHeaders: '', responseText: '', response: null, kind: 'abort' };
      fire(active.details, 'onabort', aborted);
      fire(active.details, 'onloadend', aborted);
      if (active.reject) active.reject(aborted);
    };
  };
  api.GM_xmlhttpRequest = function (details) {
    var abortFn = startXhr(details || {}, null, null);
    return { abort: abortFn };
  };

  // SPA URL change support (@grant window.onurlchange)
  if (cfg.grants.indexOf('window.onurlchange') !== -1 && !window.__scraffoldUrlWatch) {
    Object.defineProperty(window, '__scraffoldUrlWatch', { value: true, enumerable: false });
    var lastUrl = location.href;
    var checkUrlChange = function () {
      var next = location.href;
      if (next === lastUrl) return;
      lastUrl = next;
      var evt = new CustomEvent('urlchange', { detail: { url: next } });
      window.dispatchEvent(evt);
      if (typeof window.onurlchange === 'function') {
        try { window.onurlchange({ url: next }); } catch (e) { console.error(e); }
      }
    };
    ['pushState', 'replaceState'].forEach(function (fnName) {
      var orig = history[fnName];
      if (typeof orig === 'function') {
        history[fnName] = function () {
          var ret = orig.apply(this, arguments);
          checkUrlChange();
          return ret;
        };
      }
    });
    window.addEventListener('popstate', checkUrlChange);
    window.addEventListener('hashchange', checkUrlChange);
  }

  var GM = { info: cfg.info };
  var names = Object.keys(api);
  names.forEach(function (name) {
    if (!granted(name)) { api[name] = undefined; return; }
    if (name === 'GM_xmlhttpRequest') return;
    var fn = api[name];
    GM[name.replace('GM_', '')] = function () {
      var args = arguments;
      return new Promise(function (resolve, reject) {
        try { resolve(fn.apply(null, args)); } catch (e) { reject(e); }
      });
    };
  });
  if (granted('GM_xmlhttpRequest')) {
    var asyncXhr = function (details) {
      var abortFn = function () {};
      var promise = new Promise(function (resolve, reject) {
        abortFn = startXhr(details || {}, resolve, reject);
      });
      promise.abort = abortFn;
      return promise;
    };
    GM.xmlHttpRequest = asyncXhr;
    GM.xmlhttpRequest = asyncXhr;
  }
  if (GM.getResourceURL) {
    GM.getResourceUrl = GM.getResourceURL;
  }
  api.GM_info = cfg.info;
  api.GM = GM;
  api.unsafeWindow = window;

  var ran = false;
  var run = function () {
    if (ran) return;
    ran = true;
    try {
      main(api);
    } catch (e) {
      console.error('[Scaffandor] ' + cfg.info.script.name, e);
      reportLog('error', formatArgs([e]));
    }
  };

  var whenElement = function (ready) {
    if (ready()) { run(); return; }
    var observer = new MutationObserver(function () {
      if (ready()) { observer.disconnect(); run(); }
    });
    observer.observe(document, { childList: true, subtree: true });
  };

  switch (cfg.runAt) {
    case 'document-start':
      // Nothing exists yet this early: scripts expect at least the root element
      whenElement(function () { return document.documentElement; });
      break;
    case 'document-body':
      whenElement(function () { return document.body; });
      break;
    case 'document-end':
      if (document.readyState !== 'loading') run();
      else document.addEventListener('DOMContentLoaded', run, { once: true });
      break;
    default:
      if (document.readyState === 'complete') run();
      else window.addEventListener('load', run, { once: true });
      document.addEventListener('DOMContentLoaded', function () { setTimeout(run, 2000); }, { once: true });
  }
};
