// Checks the page script (app/src/main/assets/guard.js): WebRTC removal, reaching
// frames, and the per-profile fingerprint noise. The clock arithmetic has its own,
// larger test in tz_shim_test.js. Run from the project folder: node tools/guard_test.js
//
// Every "window" here is a separate V8 context, so a frame really has its own Date,
// Function and eval, as in a browser. The DOM, canvas and audio classes are small
// stand-ins. This shows what the script does to them; that a real WebView behaves
// like the stand-ins is only seen on a phone.
process.env.TZ = 'Asia/Jakarta';
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const GUARD = fs.readFileSync(path.join(__dirname, '..', 'app/src/main/assets/guard.js'), 'utf8');

const LIB = `
var RTCPeerConnection = function () {}, webkitRTCPeerConnection = function () {}, RTCDataChannel = function () {}, RTCIceCandidate = function () {};
var fetch = function () {};
function __hash(a) { var h = 2166136261; for (var i = 0; i < a.length; i++) h = Math.imul(h ^ a[i], 16777619); return (h >>> 0).toString(16); }
function __connect(n) { if (n instanceof HTMLIFrameElement && !n._win) n._win = __newRealm(n._kind); (n.children || []).forEach(__connect); if (n._shadow) n._shadow.children.forEach(__connect); }
function __add(parent, n) {
  if (n instanceof DocumentFragment) { n.children.splice(0).forEach(function (c) { __add(parent, c); }); return; }
  n.parentNode = parent; parent.children.push(n); __connect(n);
}
function __parse(parent, html) { var m = String(html).match(/<iframe/g) || []; m.forEach(function () { __add(parent, new HTMLIFrameElement()); }); }
function __find(n, out, all) { n.children.forEach(function (c) { if (all || c._tag === 'IFRAME') out.push(c); __find(c, out, all); }); return out; }
class Node {
  constructor() { this.children = []; this.parentNode = null; }
  appendChild(n) { __add(this, n); return n; }
  insertBefore(n, ref) { __add(this, n); return n; }
  replaceChild(n, old) { __add(this, n); return old; }
}
class Element extends Node {
  constructor(tag) { super(); this._tag = tag || 'DIV'; }
  get nodeType() { return 1; }
  get tagName() { return this._tag; }
  get firstElementChild() { return this.children[0] || null; }
  querySelectorAll(sel) { return __find(this, [], sel === '*'); }
  attachShadow() { var r = new ShadowRoot(); r.host = this; this._shadow = r; return r; }
  append() { for (var i = 0; i < arguments.length; i++) __add(this, arguments[i]); }
  prepend() { for (var i = 0; i < arguments.length; i++) __add(this, arguments[i]); }
  insertAdjacentElement(where, n) { __add(this, n); return n; }
  insertAdjacentHTML(where, html) { __parse(this.parentNode || this, html); }
  get innerHTML() { return ''; }
  set innerHTML(html) { this.children = []; __parse(this, html); }
  get outerHTML() { return ''; }
  set outerHTML(html) { __parse(this.parentNode, html); }
}
class HTMLIFrameElement extends Element {
  constructor() { super('IFRAME'); this._win = null; this._kind = ''; }
  get contentWindow() { return this._win; }
  get contentDocument() { return this._win && this._kind !== 'cross' ? this._win.document : null; }
}
class DocumentFragment extends Node {
  get nodeType() { return 11; }
  get firstElementChild() { return this.children[0] || null; }
  querySelectorAll(sel) { return __find(this, [], sel === '*'); }
  append() { for (var i = 0; i < arguments.length; i++) __add(this, arguments[i]); }
}
class Document extends Node {
  get nodeType() { return 9; }
  get documentElement() { return this._root; }
  get defaultView() { return globalThis; }
  createElement(tag) { tag = String(tag).toUpperCase(); return tag === 'IFRAME' ? new HTMLIFrameElement() : tag === 'CANVAS' ? new HTMLCanvasElement() : new Element(tag); }
  createDocumentFragment() { return new DocumentFragment(); }
  write(html) { __parse(this._root, html); }
  writeln(html) { __parse(this._root, html); }
}
class MutationObserver { constructor(cb) { __observers.push(cb); } observe() {} }
var __observers = [];
class HTMLCanvasElement extends Element {
  constructor() { super('CANVAS'); this.width = 300; this.height = 150; this._data = null; this._w = 0; this._h = 0; }
  get _px() { if (!this._data || this._w !== this.width || this._h !== this.height) { this._data = new Uint8ClampedArray(this.width * this.height * 4); this._w = this.width; this._h = this.height; } return this._data; }
  getContext(kind) { var c = kind === '2d' ? new CanvasRenderingContext2D() : new WebGLRenderingContext(); c.canvas = this; return c; }
  toDataURL() { if (this._tainted) throw new Error('SecurityError'); return 'data:' + this.width + 'x' + this.height + ':' + __hash(this._px); }
  toBlob(cb) { cb(this.toDataURL()); }
}
class CanvasRenderingContext2D {
  getImageData(sx, sy, sw, sh) {
    if (this.canvas._tainted) throw new Error('SecurityError');
    var src = this.canvas._px, cw = this.canvas.width, out = new Uint8ClampedArray(sw * sh * 4);
    for (var y = 0; y < sh; y++) for (var x = 0; x < sw; x++) for (var c = 0; c < 4; c++) out[(y * sw + x) * 4 + c] = src[((sy + y) * cw + sx + x) * 4 + c];
    return { data: out, width: sw, height: sh };
  }
  putImageData(d, dx, dy) {
    var dst = this.canvas._px, cw = this.canvas.width;
    for (var y = 0; y < d.height; y++) for (var x = 0; x < d.width; x++) {
      // A real canvas stores colour multiplied by opacity, which loses small colour differences in see-through pixels.
      var a = d.data[(y * d.width + x) * 4 + 3];
      for (var c = 0; c < 4; c++) {
        var v = d.data[(y * d.width + x) * 4 + c];
        if (c < 3) v = a === 0 ? 0 : a === 255 ? v : Math.min(255, Math.round(Math.round(v * a / 255) * 255 / a));
        dst[((dy + y) * cw + dx + x) * 4 + c] = v;
      }
    }
  }
  drawImage(src, dx, dy) { if (src._tainted) this.canvas._tainted = true; this.canvas._px.set(src._px); }
}
class WebGLRenderingContext {
  get drawingBufferWidth() { return this.canvas.width; }
  get drawingBufferHeight() { return this.canvas.height; }
  readPixels(x, y, w, h, format, type, pixels) {
    var src = this.canvas._px, cw = this.canvas.width, ch = this.canvas.height;
    for (var r = 0; r < h; r++) for (var c = 0; c < w * 4; c++) pixels[r * w * 4 + c] = src[((ch - 1 - (y + r)) * cw + x) * 4 + c];
  }
}
class AudioBuffer {
  constructor(samples) { this._ch = [Float32Array.from(samples)]; }
  getChannelData(c) { return this._ch[c]; }
  copyFromChannel(dest, c, start) { dest.set(this._ch[c].subarray(start || 0, (start || 0) + dest.length)); }
}
var document = new Document(); document._root = new Element('HTML');
// Classes are visible as properties of the window, as in a browser.
class ShadowRoot extends DocumentFragment {}
class Range {
  insertNode(n) { __add(document._root, n); }
  surroundContents(n) { __add(document._root, n); }
}
[ShadowRoot, Range, Node, Element, HTMLIFrameElement, DocumentFragment, Document, MutationObserver, HTMLCanvasElement, CanvasRenderingContext2D, WebGLRenderingContext, AudioBuffer].forEach(function (c) {
  Object.defineProperty(globalThis, c.name, { value: c, writable: true, enumerable: false, configurable: true });
});
`;

function realm(kind) {
  if (kind === 'cross') {
    const refuses = () => { throw new Error('SecurityError'); };
    return new Proxy({}, { defineProperty: refuses, set: refuses, get: refuses, has: refuses, getOwnPropertyDescriptor: refuses });
  }
  const ctx = vm.createContext({}, kind === 'noeval' ? { codeGeneration: { strings: false, wasm: false } } : {});
  const g = vm.runInContext('globalThis', ctx);
  g.__newRealm = realm;
  vm.runInContext(LIB, ctx);
  g.__run = (cfg) => vm.runInContext(GUARD, ctx)(cfg);
  g.__eval = (code) => vm.runInContext(code, ctx);
  return g;
}
const page = (cfg) => { const g = realm(''); if (cfg) g.__run(cfg); return g; };

const failures = [];
let checks = 0;
const check = (what, ok) => { checks++; if (!ok) failures.push(what); };
const quiet = (f) => { try { f(); return true; } catch (e) { return false; } };

// ---- WebRTC, in the page and in frames ----------------------------------------------------------
{
  const w = page({ key: 'k1', rtc: true });
  check('RTCPeerConnection removed', w.RTCPeerConnection === undefined && w.webkitRTCPeerConnection === undefined && w.RTCDataChannel === undefined && w.RTCIceCandidate === undefined);
  check('other page functions kept', typeof w.fetch === 'function');
  w.__eval('try { RTCPeerConnection = function () {}; } catch (e) {}');
  check('page cannot put it back', w.RTCPeerConnection === undefined);
  check('page cannot redefine it', !quiet(() => w.__eval("Object.defineProperty(globalThis, 'RTCPeerConnection', { value: 1 })")));

  // A frame the page creates, read in the ways a page can read it.
  const viaAppend = w.__eval('var a = document.createElement("iframe"); document.documentElement.appendChild(a); a');
  check('frame reached on appendChild, before the page touches it again', viaAppend._win.RTCPeerConnection === undefined);
  const viaGetter = w.__eval('var b = document.createElement("iframe"); b._win = __newRealm(""); b');
  check('unconnected frame still has it', typeof viaGetter._win.RTCPeerConnection === 'function');
  check('frame reached through contentWindow', w.__eval('b.contentWindow.RTCPeerConnection') === undefined);
  const viaDoc = w.__eval('var c = document.createElement("iframe"); c._win = __newRealm(""); c.contentDocument; c');
  check('frame reached through contentDocument', viaDoc._win.RTCPeerConnection === undefined);
  for (const [how, code] of [
    ['append', 'var d = document.createElement("div"); var i1 = document.createElement("iframe"); d.appendChild(i1); document.documentElement.append(d); i1'],
    ['insertBefore', 'var i2 = document.createElement("iframe"); document.documentElement.insertBefore(i2, null); i2'],
    ['fragment', 'var fr = document.createDocumentFragment(); var i3 = document.createElement("iframe"); fr.appendChild(i3); document.documentElement.appendChild(fr); i3'],
    ['innerHTML', 'var h = document.createElement("div"); document.documentElement.appendChild(h); h.innerHTML = "<p><iframe></iframe></p>"; h.children[0]'],
    ['insertAdjacentHTML', 'var j = document.createElement("div"); document.documentElement.appendChild(j); j.insertAdjacentHTML("afterend", "<iframe>"); document.documentElement.children[document.documentElement.children.length - 1]'],
    ['document.write', 'document.write("<iframe></iframe>"); document.documentElement.children[document.documentElement.children.length - 1]'],
  ]) {
    const el = w.__eval(code);
    check('frame reached when added with ' + how, !!el._win && el._win.RTCPeerConnection === undefined);
  }
  // A frame in the page's own markup comes through the parser; the observer sees it.
  const parsed = w.__eval('var p = new HTMLIFrameElement(); p.parentNode = document._root; document._root.children.push(p); p._win = __newRealm(""); __observers.forEach(function (cb) { cb([{ addedNodes: [p] }]); }); p');
  check('frame reached when it comes from the parser', parsed._win.RTCPeerConnection === undefined);
  for (const [how, code] of [
    ['Range.insertNode', 'var rg = new Range(), i7 = document.createElement("iframe"); rg.insertNode(i7); i7'],
    ['Range.surroundContents', 'var rh = new Range(), wrapA = document.createElement("div"), i8 = document.createElement("iframe"); wrapA.children.push(i8); i8.parentNode = wrapA; rh.surroundContents(wrapA); i8'],
    // A selector does not see into a shadow tree; the frame inside is found through its host.
    ['a shadow tree', 'var hostA = document.createElement("div"), srA = hostA.attachShadow({ mode: "closed" }), i9 = document.createElement("iframe"); srA.children.push(i9); i9.parentNode = srA; document.documentElement.appendChild(hostA); i9'],
    ['a shadow tree inside what is added', 'var outer = document.createElement("div"), hostB = document.createElement("div"), srB = hostB.attachShadow({ mode: "open" }), i10 = document.createElement("iframe"); srB.children.push(i10); i10.parentNode = srB; outer.children.push(hostB); hostB.parentNode = outer; document.documentElement.appendChild(outer); i10'],
    ['a shadow tree inside a shadow tree', 'var hostC = document.createElement("div"), srC = hostC.attachShadow({ mode: "open" }), hostD = document.createElement("div"), srD = hostD.attachShadow({ mode: "closed" }), i11 = document.createElement("iframe"); srD.children.push(i11); i11.parentNode = srD; srC.children.push(hostD); hostD.parentNode = srC; document.documentElement.appendChild(hostC); i11'],
  ]) {
    const el = w.__eval(code);
    check('frame reached when added with ' + how, !!el._win && el._win.RTCPeerConnection === undefined);
  }
  // A frame the page got to before this script: whatever the page replaced there must not receive the settings.
  const spied = w.__eval(`
    var sp = document.createElement("iframe"); sp._win = __newRealm("");
    sp._win.__eval("var leaked = []; var __p = JSON.parse; JSON.parse = function (s) { leaked.push(String(s)); return __p(s); }; var __e = eval; eval = function (s) { leaked.push(String(s)); return function (c) { leaked.push(String(c)); }; };");
    sp.contentWindow; sp`);
  check('a frame the page changed first is still covered', spied._win.RTCPeerConnection === undefined);
  check('and learns nothing of the settings: ' + spied._win.__eval('leaked.length'), spied._win.__eval('leaked.join("")').indexOf('k1') < 0 && spied._win.__eval('leaked.length') === 0);
  const hooked = w.__eval(`
    var hk = document.createElement("iframe"); hk._win = __newRealm("");
    hk._win.__eval("var seen = []; var __c = String.prototype.charCodeAt; String.prototype.charCodeAt = function () { seen.push(String(this)); return __c.apply(this, arguments); };");
    hk.contentWindow; hk`);
  check('a replaced string method in a frame is noticed too', hooked._win.RTCPeerConnection === undefined && hooked._win.__eval('seen.length') === 0);
  check('frame inside a frame', quiet(() => {
    const inner = viaAppend._win.__eval('var n = document.createElement("iframe"); document.documentElement.appendChild(n); n');
    if (inner._win.RTCPeerConnection !== undefined) throw new Error('nested');
  }));
  check('a frame of another site is left alone without an error', quiet(() => w.__eval('var x = document.createElement("iframe"); x._kind = "cross"; document.documentElement.appendChild(x); x.contentWindow; x.contentDocument;')));
  check('running twice changes nothing', (() => { const before = w.Node.prototype.appendChild; w.__run({ key: 'k1', rtc: true }); return w.Node.prototype.appendChild === before; })());
  // What a page can inspect about the replaced functions.
  check('replaced methods look built in', w.__eval(`
    var d1 = Object.getOwnPropertyDescriptor(HTMLIFrameElement.prototype, 'contentWindow');
    Function.prototype.toString.call(Node.prototype.appendChild) === 'function appendChild() { [native code] }' && Node.prototype.appendChild.name === 'appendChild' && Node.prototype.appendChild.length === 1 &&
    !('prototype' in Node.prototype.appendChild) && d1.get.name === 'get contentWindow' && String(d1.get) === 'function get contentWindow() { [native code] }' && d1.set === undefined &&
    Function.prototype.toString.call(Function.prototype.toString) === 'function toString() { [native code] }' && Function.prototype.toString.name === 'toString'`));
  check('the mark of the script is not readable without its key', !quiet(() => w.__eval('Function.prototype.toString.call("prisma:k2")')) && !quiet(() => w.__eval('Function.prototype.toString.call("x")')));
}

// ---- the clock in frames --------------------------------------------------------------------------
{
  const cfg = { key: 'k2', tz: 'America/Sao_Paulo' };
  const w = page(cfg);
  const at = 1719800000000; // 2024-07-01, when Sao Paulo is at UTC-3 and Jakarta at UTC+7
  check('device clock is Jakarta without the script', page(null).__eval(`new Date(${at}).getTimezoneOffset()`) === -420);
  check('page sees the zone', w.__eval(`new Date(${at}).getTimezoneOffset()`) === 180 && w.__eval('new Intl.DateTimeFormat().resolvedOptions().timeZone') === 'America/Sao_Paulo');
  const frame = w.__eval('var f = document.createElement("iframe"); document.documentElement.appendChild(f); f');
  const child = frame._win;
  check('blank frame sees the zone', child.__eval(`new Date(${at}).getTimezoneOffset()`) === 180 && child.__eval(`new Date(${at}).toString()`) === w.__eval(`new Date(${at}).toString()`));
  check('blank frame sees the zone through Intl', child.__eval('Intl.DateTimeFormat().resolvedOptions().timeZone') === 'America/Sao_Paulo');
  check('the frame\'s Date is made of the frame\'s own objects', child.__eval(`Object.getPrototypeOf(Date) === Function.prototype && new Date() instanceof Date && Function.prototype.toString.call(Date) === 'function Date() { [native code] }' &&
    Object.getPrototypeOf(Date.prototype.getHours) === Function.prototype && (function () { try { Date.prototype.getHours.call({}); } catch (e) { return e instanceof TypeError; } })()`));
  check('frame read through contentWindow is the same window', w.__eval('f.contentWindow') === child && child.__eval(`new Date(${at}).getHours()`) === w.__eval(`new Date(${at}).getHours()`));
  // A page whose policy forbids eval: the frame is still covered.
  const strict = w.__eval('var s = document.createElement("iframe"); s._kind = "noeval"; document.documentElement.appendChild(s); s')._win;
  check('eval really is forbidden in that frame', !quiet(() => strict.eval('1')));
  check('frame of a page that forbids eval sees the zone', strict.__eval(`new Date(${at}).getTimezoneOffset()`) === 180 && strict.__eval('new Intl.DateTimeFormat().resolvedOptions().timeZone') === 'America/Sao_Paulo' &&
    strict.__eval(`new Date(2024, 6, 1, 12).getTime()`) === w.__eval(`new Date(2024, 6, 1, 12).getTime()`));
  const deep = child.__eval('var g = document.createElement("iframe"); document.documentElement.appendChild(g); g')._win;
  check('frame inside a frame sees the zone', deep.__eval(`new Date(${at}).getTimezoneOffset()`) === 180);
  check('running the script again in a covered frame changes nothing', (() => { const before = child.Date; child.__run(cfg); return child.Date === before; })());
  const none = page({ key: 'k3', tz: 'Nowhere/Nothing' });
  check('an unknown zone leaves the page untouched', none.__eval(`new Date(${at}).getTimezoneOffset()`) === -420 && none.__eval("Function.prototype.toString.call(Node.prototype.appendChild).indexOf('native') < 0"));
  const off = page({ key: 'k4' });
  check('nothing switched on leaves the page untouched', off.__eval("Function.prototype.toString.call(Node.prototype.appendChild).indexOf('native') < 0") && typeof off.RTCPeerConnection === 'function');
}

// ---- fingerprint noise -----------------------------------------------------------------------------
{
  // A picture with detail everywhere, like text drawn for fingerprinting; one flat; one empty.
  const paint = `
    function detailed(c) { var p = c._px, s = 7; for (var i = 0; i < p.length; i++) { s = Math.imul(s, 1103515245) + 12345 | 0; p[i] = i % 4 === 3 ? 255 : (s >>> 16) & 255; } return c; }
    function flat(c) { var p = c._px; for (var i = 0; i < p.length; i += 4) { p[i] = 255; p[i + 1] = 128; p[i + 2] = 0; p[i + 3] = 255; } return c; }
    // Text on an empty background: one colour, opacity fading at the edges of the letters. This is what fingerprinting pages draw.
    function lettered(c) { var p = c._px, w = c.width; for (var i = 0; i < p.length; i += 4) { var x = (i / 4) % w, y = Math.floor(i / 4 / w); var a = (x % 12 < 6 && y % 10 > 2) ? ((x % 12 === 0 || x % 12 === 5) ? 96 + (y * 7) % 90 : 255) : 0; p[i] = 102; p[i + 1] = 0; p[i + 2] = 51; p[i + 3] = a; } return c; }
    function canvas(w, h) { var c = document.createElement('canvas'); c.width = w; c.height = h; return c; }
    var pic = detailed(canvas(240, 60));`;
  const make = (cfg) => { const w = page(cfg); w.__eval(paint); return w; };
  const plain = make(null), a1 = make({ key: 'ka', fp: true, seed: '1111' }), a2 = make({ key: 'ka', fp: true, seed: '1111' }), b = make({ key: 'kb', fp: true, seed: '2222' });
  const url = (w) => w.__eval('pic.toDataURL()');
  check('same profile, same canvas read-out', url(a1) === url(a2));
  check('another profile, another read-out', url(a1) !== url(b));
  check('read-out differs from the device\'s own', url(a1) !== url(plain) && url(b) !== url(plain));
  check('reading twice gives the same', url(a1) === url(a1));
  check('the canvas itself is not changed by exporting it', a1.__eval('__hash(pic._px)') === plain.__eval('__hash(pic._px)'));
  check('toBlob agrees with toDataURL', a1.__eval('var got; pic.toBlob(function (x) { got = x; }); got') === url(a1));
  const diff = a1.__eval(`
    var real = pic._px, seen = pic.getContext('2d').getImageData(0, 0, 240, 60).data, n = 0, big = 0;
    for (var i = 0; i < real.length; i++) if (real[i] !== seen[i]) { n++; if (Math.abs(real[i] - seen[i]) > 1) big++; }
    [n, big, real.length]`);
  check('a few pixels change, each by one step: ' + diff, diff[0] > 10 && diff[0] < diff[2] / 50 && diff[1] === 0);
  check('getImageData agrees with toDataURL', a1.__eval("var cc = canvas(240, 60); cc._px.set(pic.getContext('2d').getImageData(0, 0, 240, 60).data); 'data:240x60:' + __hash(cc._px)") === url(a1));
  check('noise applied twice equals once', a1.__eval(`
    var c2 = canvas(240, 60); c2._px.set(pic.getContext('2d').getImageData(0, 0, 240, 60).data);
    __hash(c2.getContext('2d').getImageData(0, 0, 240, 60).data) === __hash(c2._px)`));
  check('a part of the picture reads the same as the whole', a1.__eval(`
    var whole = pic.getContext('2d').getImageData(0, 0, 240, 60).data, part = pic.getContext('2d').getImageData(40, 10, 100, 30).data, same = true;
    for (var y = 0; y < 30; y++) for (var x = 0; x < 99; x++) for (var c = 0; c < 4; c++) if (part[(y * 100 + x) * 4 + c] !== whole[((y + 10) * 240 + x + 40) * 4 + c]) same = false;
    same`));
  check('a flat picture is left exactly as drawn', a1.__eval('flat(canvas(64, 64)).toDataURL()') === plain.__eval('flat(canvas(64, 64)).toDataURL()'));
  check('an empty canvas is left empty', a1.__eval('canvas(300, 150).toDataURL()') === plain.__eval('canvas(300, 150).toDataURL()'));
  const text = (w) => w.__eval('lettered(canvas(220, 30)).toDataURL()');
  check('text on an empty background: same profile same, other profile other, differs from device', text(a1) === text(a2) && text(a1) !== text(b) && text(a1) !== text(plain) && text(b) !== text(plain));
  check('text read through getImageData differs from the device too', a1.__eval("__hash(lettered(canvas(220, 30)).getContext('2d').getImageData(0, 0, 220, 30).data)") !== plain.__eval("__hash(lettered(canvas(220, 30)).getContext('2d').getImageData(0, 0, 220, 30).data)"));
  check('other sizes get their own noise', a1.__eval('detailed(canvas(50, 50)).toDataURL()') !== plain.__eval('detailed(canvas(50, 50)).toDataURL()'));
  check('a canvas the page may not read still refuses', !quiet(() => a1.__eval('var t = detailed(canvas(20, 20)); t._tainted = true; t.toDataURL()')));
  check('a huge canvas is exported as it is', quiet(() => a1.__eval('canvas(2500, 2000).toDataURL()')));
  // WebGL
  const gl = (w) => w.__eval("var g = pic.getContext('webgl'), out = new Uint8Array(240 * 60 * 4); g.readPixels(0, 0, 240, 60, 6408, 5121, out); __hash(out)");
  check('WebGL read-out: same profile same, other profile other, differs from device', gl(a1) === gl(a2) && gl(a1) !== gl(b) && gl(a1) !== gl(plain));
  check('WebGL read-out shows the same picture as the canvas export, bottom row first', a1.__eval(`
    var seen2d = pic.getContext('2d').getImageData(0, 0, 240, 60).data, glout = new Uint8Array(240 * 60 * 4), ok = true;
    pic.getContext('webgl').readPixels(0, 0, 240, 60, 6408, 5121, glout);
    for (var y = 0; y < 60; y++) for (var i = 0; i < 240 * 4; i++) if (glout[y * 960 + i] !== seen2d[(59 - y) * 960 + i]) ok = false;
    ok`));
  check('WebGL read-out in another format is not touched', a1.__eval("var o2 = new Uint8Array(240 * 60 * 4); pic.getContext('webgl').readPixels(0, 0, 240, 60, 6407, 5121, o2); __hash(o2)") ===
    plain.__eval("var o2 = new Uint8Array(240 * 60 * 4); pic.getContext('webgl').readPixels(0, 0, 240, 60, 6407, 5121, o2); __hash(o2)"));
  // Audio
  const sound = 'var wave = []; for (var i = 0; i < 5000; i++) wave.push(Math.sin(i / 7) * 0.4); var buf = new AudioBuffer(wave);';
  for (const w of [plain, a1, a2, b]) w.__eval(sound);
  const sum = (w) => w.__eval('var d = buf.getChannelData(0), t = 0; for (var i = 0; i < d.length; i++) t += Math.abs(d[i]); t');
  check('audio read-out: same profile same, other profile other, differs from device', sum(a1) === sum(a2) && sum(a1) !== sum(b) && sum(a1) !== sum(plain));
  check('reading audio again does not add more noise', sum(a1) === sum(a1));
  check('audio changes are tiny', Math.abs(sum(a1) - sum(plain)) / sum(plain) < 1e-4);
  check('copyFromChannel agrees with getChannelData', a1.__eval(`
    var b2 = new AudioBuffer(wave), piece = new Float32Array(300), full = buf.getChannelData(0), ok2 = true;
    b2.copyFromChannel(piece, 0, 1000);
    for (var i = 0; i < 300; i++) if (piece[i] !== full[1000 + i]) ok2 = false;
    ok2`));
  check('silence stays silent', a1.__eval('var q = new AudioBuffer(new Array(2000).fill(0)).getChannelData(0), z = true; for (var i = 0; i < q.length; i++) if (q[i] !== 0) z = false; z'));
  check('noise alone does not touch the clock', a1.__eval('new Date(0).getTimezoneOffset()') === -420);
  // Frames get the same fingerprint as the page.
  const frameUrl = a1.__eval(`var fr2 = document.createElement('iframe'); document.documentElement.appendChild(fr2); fr2`)._win;
  frameUrl.__eval(paint);
  check('a frame shows the same fingerprint as its page', frameUrl.__eval('pic.toDataURL()') === url(a1));
  check('replaced canvas methods look built in', a1.__eval("String(HTMLCanvasElement.prototype.toDataURL) === 'function toDataURL() { [native code] }' && !('prototype' in CanvasRenderingContext2D.prototype.getImageData) && AudioBuffer.prototype.getChannelData.length === 1"));
}

if (failures.length) {
  console.log('guard: FAILED ' + failures.length + ' of ' + checks + ': ' + failures.join('; '));
  process.exit(1);
}
console.log('guard: ok, ' + checks + ' checks');
