(function micaUserScriptRuntime(config) {
  'use strict';
  var KEY_LIMIT = 128, KEY_COUNT_LIMIT = 256, VALUE_BYTES_LIMIT = 262144, CSS_LIMIT = 65536, COMMAND_LIMIT = 20;
  var UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
  var GRANTS = ['GM_getValue', 'GM_setValue', 'GM_deleteValue', 'GM_addStyle', 'GM_addElement', 'GM_registerMenuCommand'];
  function bytes(value) {
    var total = 0;
    for (var i = 0; i < value.length; i++) {
      var code = value.charCodeAt(i);
      if (code < 0x80) total += 1;
      else if (code < 0x800) total += 2;
      else if (code >= 0xd800 && code <= 0xdbff && i + 1 < value.length && value.charCodeAt(i + 1) >= 0xdc00 && value.charCodeAt(i + 1) <= 0xdfff) { total += 4; i++; }
      else total += 3;
    }
    return total;
  }
  function glob(pattern, value) {
    var p = 0, v = 0, star = -1, retry = 0;
    while (v < value.length) {
      if (pattern.charAt(p) === '*') { star = p++; retry = v; }
      else if (p < pattern.length && pattern.charAt(p) === value.charAt(v)) { p++; v++; }
      else if (star >= 0) { p = star + 1; v = ++retry; }
      else return false;
    }
    while (pattern.charAt(p) === '*') p++;
    return p === pattern.length;
  }
  function matchPattern(pattern, href) {
    if (typeof pattern !== 'string' || pattern.length > 512 || href.length > 8192) return false;
    var parts = /^(http|https|\*):\/\/([^/]+)(\/.*)$/.exec(pattern);
    if (!parts) return false;
    var loc = window.location;
    if (parts[1] !== '*' && parts[1] + ':' !== loc.protocol) return false;
    var host = String(loc.hostname || '').toLowerCase(), expected = parts[2].toLowerCase();
    if (expected !== '*') {
      if (expected.slice(0, 2) === '*.') {
        var suffix = expected.slice(2);
        if (host !== suffix && !(host.length > suffix.length && host.slice(-suffix.length - 1) === '.' + suffix)) return false;
      } else if (expected !== host) return false;
    }
    return glob(parts[3], String(loc.pathname || '') + String(loc.search || ''));
  }
  function matches(script, href) {
    if (!Array.isArray(script.patterns) || !script.patterns.length || script.patterns.length > 64) return false;
    if (Array.isArray(script.excludeMatches) && script.excludeMatches.length > 64) return false;
    try {
      for (var i = 0; i < script.patterns.length; i++) if (matchPattern(script.patterns[i], href)) {
        if (Array.isArray(script.excludeMatches)) for (var j = 0; j < script.excludeMatches.length; j++) if (matchPattern(script.excludeMatches[j], href)) return false;
        return true;
      }
    } catch (e) {}
    return false;
  }
  function appendNode(node, parent) {
    if (parent) {
      if (typeof parent.appendChild !== 'function') throw new TypeError('GM_addElement 父节点无效');
      parent.appendChild(node);
      return node;
    }
    var host = document.head || document.documentElement;
    if (host) host.appendChild(node);
    else if (typeof document.addEventListener === 'function') {
      document.addEventListener('DOMContentLoaded', function () {
        try { var target = document.head || document.documentElement; if (target) target.appendChild(node); } catch (e) {}
      }, { once: true });
    }
    return node;
  }
  function createState(script) {
    var store = new Map(), pending = new Map(), commands = [], callbacks = new Map(), sequence = 0, lastCommands = null;
    if (Array.isArray(script.values)) {
      for (var i = 0; i < script.values.length && i < KEY_COUNT_LIMIT; i++) {
        var pair = script.values[i];
        if (!Array.isArray(pair) || pair.length !== 2 || typeof pair[0] !== 'string' || !pair[0] || pair[0].length > KEY_LIMIT) continue;
        try { var serialized = JSON.stringify(pair[1]); if (typeof serialized === 'string') store.set(pair[0], serialized); } catch (e) {}
      }
    }
    function checkKey(name, label) {
      if (typeof name !== 'string' || !name || name.length > KEY_LIMIT) throw new TypeError(label + ' 键名须为 1–128 字符的文本');
    }
    function read(name, fallback) {
      checkKey(name, 'GM_getValue');
      if (store.has(name)) { try { return JSON.parse(store.get(name)); } catch (e) { return fallback; } }
      return fallback;
    }
    function write(name, value) {
      checkKey(name, 'GM_setValue');
      var serialized;
      try { serialized = JSON.stringify(value); } catch (e) { throw new Error('GM_setValue 的值无法序列化为 JSON'); }
      if (typeof serialized !== 'string') throw new Error('GM_setValue 的值无法序列化为 JSON');
      if (serialized.length > VALUE_BYTES_LIMIT || bytes(serialized) > VALUE_BYTES_LIMIT) throw new Error('用户脚本存储值超过 256 KiB 上限');
      var used = 0, count = store.size;
      store.forEach(function (existing, key) { used += bytes(key) + bytes(existing); });
      if (store.has(name)) used -= bytes(name) + bytes(store.get(name)); else count++;
      if (count > KEY_COUNT_LIMIT) throw new Error('用户脚本存储键数量超过 256 个上限');
      if (used + bytes(name) + bytes(serialized) > VALUE_BYTES_LIMIT) throw new Error('用户脚本存储空间不足（每脚本上限 256 KiB）');
      store.set(name, serialized); pending.set(name, 's');
    }
    function remove(name) {
      checkKey(name, 'GM_deleteValue');
      if (store.has(name)) { store.delete(name); pending.set(name, 'd'); }
    }
    function addStyle(css) {
      if (typeof css !== 'string' || css.length > CSS_LIMIT) throw new TypeError('GM_addStyle 须为不超过 64 KiB 的样式文本');
      var style = document.createElement('style');
      style.textContent = css;
      return appendNode(style, null);
    }
    function addElement(parentOrTag, tagOrAttributes, attributes) {
      var parent = null, tag = parentOrTag, attrs = tagOrAttributes;
      if (typeof parentOrTag === 'object' && parentOrTag !== null) { parent = parentOrTag; tag = tagOrAttributes; attrs = attributes; }
      if (typeof tag !== 'string' || !/^[a-zA-Z][a-zA-Z0-9-]{0,63}$/.test(tag)) throw new TypeError('GM_addElement 标签名无效');
      var element = document.createElement(tag);
      if (attrs !== undefined && attrs !== null) {
        if (typeof attrs !== 'object' || Array.isArray(attrs)) throw new TypeError('GM_addElement 属性无效');
        var names = Object.keys(attrs);
        if (names.length > 32) throw new Error('GM_addElement 属性最多 32 个');
        for (var i = 0; i < names.length; i++) {
          var key = names[i];
          if (!/^[a-zA-Z_:][-a-zA-Z0-9_:.]{0,127}$/.test(key) || /^on/i.test(key)) throw new TypeError('GM_addElement 属性名无效');
          var value = attrs[key];
          if (typeof value !== 'string' && typeof value !== 'number' && typeof value !== 'boolean') throw new TypeError('GM_addElement 属性值须为文本或数字');
          element.setAttribute(key, String(value));
        }
      }
      return appendNode(element, parent);
    }
    function registerCommand(caption, callback, accessKey) {
      if (typeof caption !== 'string') throw new TypeError('GM_registerMenuCommand 标题须为文本');
      var text = caption.replace(/^\s+|\s+$/g, '');
      if (!text || text.length > 60) throw new Error('菜单命令标题须为 1–60 字符');
      if (typeof callback !== 'function') throw new TypeError('GM_registerMenuCommand 回调须为函数');
      if (accessKey !== undefined && (typeof accessKey !== 'string' || accessKey.length > 32)) throw new TypeError('菜单快捷键无效');
      if (commands.length >= COMMAND_LIMIT) throw new Error('每个脚本最多注册 20 个菜单命令');
      var id = 'c' + (++sequence);
      commands.push({ id: id, caption: text });
      callbacks.set(id, callback);
      return id;
    }
    var helpers = {
      GM_getValue: read, GM_setValue: write, GM_deleteValue: remove,
      GM_addStyle: addStyle, GM_addElement: addElement, GM_registerMenuCommand: registerCommand
    };
    function poll() {
      var result = {};
      if (pending.size) {
        var sets = [], deletes = [];
        pending.forEach(function (operation, key) {
          if (operation === 'd') deletes.push(key);
          else { try { sets.push([key, JSON.parse(store.get(key))]); } catch (e) {} }
        });
        pending.clear();
        if (sets.length) result.v = sets;
        if (deletes.length) result.d = deletes;
      }
      var list = commands.map(function (item) { return [item.id, item.caption]; });
      var serialized = JSON.stringify(list);
      if (serialized !== lastCommands) { lastCommands = serialized; result.c = list; }
      if (!result.v && !result.d && !result.c) return '';
      return JSON.stringify(result);
    }
    function runtime(action, argument) {
      try {
        if (action === 'poll') return poll();
        if (action === 'invoke') {
          var callback = callbacks.get(String(argument));
          if (typeof callback !== 'function') return '0';
          try { callback.call(window); return '1'; } catch (e) { return '0'; }
        }
      } catch (e) {}
      return '';
    }
    return { store: store, helpers: helpers, runtime: runtime };
  }
  function runScript(script, index) {
    if (!script || typeof script !== 'object' || typeof script.id !== 'string' || !UUID.test(script.id) ||
        typeof script.nonce !== 'string' || !UUID.test(script.nonce) || typeof script.source !== 'string' ||
        bytes(script.source) > 614400) return 'skipped';
    var marker = '__mica_userscript_' + script.id;
    if (Object.prototype.hasOwnProperty.call(document, marker)) return 'skipped';
    var registryKey = '__mica_userscript_rt_' + script.nonce;
    if (Object.prototype.hasOwnProperty.call(document, registryKey)) return 'skipped';
    Object.defineProperty(document, marker, { value: true, enumerable: false, writable: false, configurable: false });
    var state = createState(script);
    Object.defineProperty(document, registryKey, { value: state.runtime, enumerable: false, writable: false, configurable: false });
    var names = [], values = [];
    var grants = Array.isArray(script.grants) ? script.grants : [];
    for (var i = 0; i < GRANTS.length; i++) if (grants.indexOf(GRANTS[i]) >= 0) { names.push(GRANTS[i]); values.push(state.helpers[GRANTS[i]]); }
    var fn;
    if (names.length) fn = new Function(names.join(','), script.source);
    else fn = new Function(script.source);
    var result = fn.apply(window, values);
    if (result && typeof result.then === 'function') Promise.resolve(result).catch(function () {});
    return 'executed';
  }
  try {
    if (!config || typeof config !== 'object') return 'skipped';
    if (window.top!==window.self) return 'skipped';
    if (config.stage === 'start') {
      if (document.readyState!=='loading') return 'skipped';
    } else if (config.stage === 'end') {
      if (document.readyState!=='complete') return 'skipped';
    } else return 'skipped';
    if (typeof config.url === 'string' && window.location.href !== config.url) return 'skipped';
    if (!Array.isArray(config.scripts) || !config.scripts.length || config.scripts.length > 50) return 'skipped';
    var status = 'skipped';
    for (var n = 0; n < config.scripts.length; n++) {
      var script = config.scripts[n];
      try {
        if (!script || typeof script !== 'object') continue;
        if (typeof config.url !== 'string') {
          if (script.runAt !== 'start' && script.runAt !== undefined) continue;
          if (!matches(script, window.location.href)) continue;
        }
        var outcome = runScript(script, n);
        if (outcome === 'executed') status = 'executed';
      } catch (e) {
        if (status !== 'failed') status = 'failed';
      }
    }
    return status;
  } catch (e) { return 'skipped'; }
})
