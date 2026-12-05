(function prismaGuard(CFG) {
  // What a page of a profile is allowed to see. Runs before the page's own
  // scripts. CFG: { key, rtc, tz, fp, seed }.
  //   rtc  remove WebRTC, which would show the device's real IP past the proxy
  //   tz   show the clock of this time zone instead of the device's
  //   fp   add a small per-profile noise to canvas, WebGL and audio read-outs,
  //        so every profile has its own, stable fingerprint
  // WebView does not run this script in blank frames a page creates, and a page
  // can read the untouched values from there. So the script also applies itself
  // to every same-origin frame, at the moment the frame is put into the page.
  // Not covered: web workers, frames in a shadow tree written in the page's markup
  // (<template shadowrootmode>), and a page written to detect this kind of change.
  // Checked by tools/guard_test.js and tools/tz_shim_test.js.
  'use strict';
  try {
    if (typeof CFG === 'string') CFG = JSON.parse(CFG);
    var SELF = globalThis, KEY = 'prisma:' + CFG.key, TZ = CFG.tz || '';
    var CFG_JSON = JSON.stringify(CFG);
    // Kept from before any page script ran, to tell the browser's own functions from a page's.
    var NATIVE = Function.prototype.toString, APPLY = Reflect.apply;
    if (TZ) {
      try {
        new Intl.DateTimeFormat('en-US', { timeZone: TZ });
      } catch (e) {
        TZ = ''; // a zone this WebView does not know: leave the clock alone
      }
    }
    if (!CFG.rtc && !TZ && !CFG.fp) return;
    var SRC = '';
    try {
      SRC = '(' + Function.prototype.toString.call(prismaGuard) + ')';
    } catch (e) {}

    /** Whether this script already ran in window w. Only this script knows KEY. */
    var applied = function (w) {
      try {
        return w.Function.prototype.toString.call(KEY) === KEY;
      } catch (e) {
        return false;
      }
    };

    /**
     * Whether the built-in functions this script uses are still the browser's own in window w.
     * In a frame the page reached first they may have been replaced, and running the script
     * there would hand its settings (the key, the noise seed) to the page.
     */
    var pristine = function (w) {
      try {
        var F = w.Function.prototype, O = w.Object;
        var used = [
          [w.eval, 'eval'], [w.JSON.parse, 'parse'], [w.JSON.stringify, 'stringify'], [F.toString, 'toString'], [F.call, 'call'], [F.apply, 'apply'],
          [w.Reflect.apply, 'apply'], [O.defineProperty, 'defineProperty'], [O.getOwnPropertyDescriptor, 'getOwnPropertyDescriptor'], [O.keys, 'keys'],
          [w.String.prototype.charCodeAt, 'charCodeAt'], [w.Math.imul, 'imul'], [w.Math.floor, 'floor'], [w.Array.prototype.forEach, 'forEach'],
          [w.WeakMap, 'WeakMap'], [w.Int32Array, 'Int32Array'], [w.Intl.DateTimeFormat, 'DateTimeFormat'],
        ];
        for (var i = 0; i < used.length; i++) {
          if (APPLY(NATIVE, used[i][0], []) !== 'function ' + used[i][1] + '() { [native code] }') return false;
        }
        return true;
      } catch (e) {
        return false;
      }
    };

    /** Applies everything to window w: this one, or a same-origin frame. */
    var install = function (w) {
      try {
        if (!w || applied(w)) return;
        if (w !== SELF && SRC && pristine(w)) {
          // Run inside the frame itself, so that what it sees is made of its own objects.
          // A page that forbids eval, or a frame the page has already changed, gets the same
          // result built from this window instead.
          try {
            var f = (0, w.eval)(SRC);
            if (typeof f === 'function') f(CFG_JSON);
          } catch (e) {}
          if (applied(w)) return;
        }
        var mk = masker(w);
        if (CFG.rtc) rtc(w);
        if (TZ) clock(w, mk);
        if (CFG.fp) noise(w, mk);
        frames(w, mk);
      } catch (e) {
        // Another site's frame, or a window that is going away.
      }
    };

    // ---- functions that describe themselves the way built-in ones do -------------------------

    var masker = function (w) {
      var masks = new WeakMap(), native = w.Function.prototype.toString;
      var mask = function (f, name, length) {
        masks.set(f, 'function ' + name + '() { [native code] }');
        Object.defineProperty(f, 'name', { value: name, configurable: true });
        if (length !== undefined) Object.defineProperty(f, 'length', { value: length, configurable: true });
        return f;
      };
      /** A function without a prototype of its own, like a built-in method, that runs impl. */
      var wrap = function (name, length, impl) {
        return mask({ f() { return impl.apply(this, arguments); } }.f, name, length);
      };
      w.Function.prototype.toString = wrap('toString', 0, function () {
        if (this === KEY) return KEY;
        var m = masks.get(this);
        return m !== undefined ? m : native.call(this);
      });
      return {
        mask: mask,
        wrap: wrap,
        def: function (target, name, impl, length) {
          Object.defineProperty(target, name, { value: wrap(name, length, impl), writable: true, enumerable: false, configurable: true });
        },
        /** Replaces method `name` of target, keeping its name and length. make(original) returns the new behaviour. */
        method: function (target, name, make) {
          try {
            var d = target && Object.getOwnPropertyDescriptor(target, name);
            if (!d || typeof d.value !== 'function') return;
            Object.defineProperty(target, name, { value: wrap(name, d.value.length, make(d.value)), writable: d.writable, enumerable: d.enumerable, configurable: d.configurable });
          } catch (e) {}
        },
        /** Replaces the getter and/or setter of accessor `name` of target. */
        accessor: function (target, name, makeGet, makeSet) {
          try {
            var d = target && Object.getOwnPropertyDescriptor(target, name);
            if (!d || !d.get) return;
            Object.defineProperty(target, name, {
              get: makeGet ? wrap('get ' + name, 0, makeGet(d.get)) : d.get,
              set: makeSet && d.set ? wrap('set ' + name, 1, makeSet(d.set)) : d.set,
              enumerable: d.enumerable, configurable: d.configurable,
            });
          } catch (e) {}
        },
      };
    };

    // ---- WebRTC --------------------------------------------------------------------------------

    var rtc = function (w) {
      var names = ['RTCPeerConnection', 'webkitRTCPeerConnection', 'mozRTCPeerConnection', 'RTCDataChannel', 'RTCSessionDescription', 'RTCIceCandidate', 'RTCRtpSender', 'RTCRtpReceiver'];
      for (var i = 0; i < names.length; i++) {
        try {
          Object.defineProperty(w, names[i], { value: undefined, writable: false, configurable: false });
        } catch (e) {
          try { w[names[i]] = undefined; } catch (f) {}
        }
      }
    };

    // ---- frames --------------------------------------------------------------------------------

    var frames = function (w, mk) {
      var E = w.Element && w.Element.prototype, N = w.Node && w.Node.prototype;
      if (!E || !N) return;
      var FRAME = { IFRAME: 1, FRAME: 1, OBJECT: 1 }, SEL = 'iframe,frame,object';
      var windowOf = {};
      ['HTMLIFrameElement', 'HTMLFrameElement', 'HTMLObjectElement'].forEach(function (cls) {
        var d = w[cls] && Object.getOwnPropertyDescriptor(w[cls].prototype, 'contentWindow');
        if (d && d.get) windowOf[cls === 'HTMLIFrameElement' ? 'IFRAME' : cls === 'HTMLFrameElement' ? 'FRAME' : 'OBJECT'] = d.get;
      });
      var tagOf = Object.getOwnPropertyDescriptor(E, 'tagName');
      var tag = function (el) { try { return tagOf && tagOf.get ? tagOf.get.call(el) : el.tagName; } catch (e) { return ''; } };
      var qsa = E.querySelectorAll, qsaFragment = w.DocumentFragment && w.DocumentFragment.prototype.querySelectorAll;
      // Element -> its shadow tree, once the page has made one. A selector does not look into
      // shadow trees, so frames inside them are found through this.
      var hosts = null;
      var shadowed = function (n, query, out) {
        var own = hosts.get(n);
        if (own) collect(own, out);
        if (!n.firstElementChild) return;
        var all = query.call(n, '*');
        if (all.length > 4000) return;
        for (var i = 0; i < all.length; i++) {
          var root = hosts.get(all[i]);
          if (root) collect(root, out);
        }
      };
      var patch = function (el) {
        try {
          var get = windowOf[tag(el)];
          if (get) install(get.call(el));
        } catch (e) {}
      };
      /** The frame elements in node n (itself included), found before n is moved. */
      var collect = function (n, out) {
        try {
          if (!n || typeof n !== 'object') return;
          var type = n.nodeType, list = null;
          if (type === 1) {
            if (FRAME[tag(n)]) out.push(n);
            if (n.firstElementChild) list = qsa.call(n, SEL);
            if (hosts) shadowed(n, qsa, out);
          } else if (type === 11 && qsaFragment) {
            list = qsaFragment.call(n, SEL);
            if (hosts) shadowed(n, qsaFragment, out);
          }
          if (list) for (var i = 0; i < list.length; i++) out.push(list[i]);
        } catch (e) {}
      };
      var scan = function (root) {
        var out = [];
        collect(root, out);
        for (var i = 0; i < out.length; i++) patch(out[i]);
      };

      // Reading a frame's window or document.
      ['HTMLIFrameElement', 'HTMLFrameElement', 'HTMLObjectElement', 'HTMLEmbedElement'].forEach(function (cls) {
        var proto = w[cls] && w[cls].prototype;
        if (!proto) return;
        mk.accessor(proto, 'contentWindow', function (get) {
          return function () { var r = get.call(this); install(r); return r; };
        });
        mk.accessor(proto, 'contentDocument', function (get) {
          return function () { var r = get.call(this); try { if (r) install(r.defaultView); } catch (e) {} return r; };
        });
        mk.method(proto, 'getSVGDocument', function (orig) {
          return function () { var r = orig.apply(this, arguments); try { if (r) install(r.defaultView); } catch (e) {} return r; };
        });
      });

      // Putting nodes into the page: a frame gets its window at that moment, and a page can
      // reach it at once through window[0] without touching the element again.
      var inserting = function (orig) {
        return function () {
          var found = [];
          for (var i = 0; i < arguments.length; i++) collect(arguments[i], found);
          var r = orig.apply(this, arguments);
          for (var j = 0; j < found.length; j++) patch(found[j]);
          return r;
        };
      };
      ['appendChild', 'insertBefore', 'replaceChild'].forEach(function (name) { mk.method(N, name, inserting); });
      var many = ['append', 'prepend', 'after', 'before', 'replaceWith', 'replaceChildren', 'insertAdjacentElement'];
      [E, w.Document && w.Document.prototype, w.DocumentFragment && w.DocumentFragment.prototype, w.CharacterData && w.CharacterData.prototype].forEach(function (proto) {
        if (proto) many.forEach(function (name) { mk.method(proto, name, inserting); });
      });
      // A text selection can place nodes too.
      if (w.Range) ['insertNode', 'surroundContents'].forEach(function (name) { mk.method(w.Range.prototype, name, inserting); });
      /** Frames that arrive in `node` by a way not replaced above (the parser) are seen here, a moment later. */
      var watch = function (node) {
        try {
          if (!w.MutationObserver) return;
          new w.MutationObserver(function (records) {
            for (var i = 0; i < records.length; i++) {
              var added = records[i].addedNodes;
              for (var j = 0; j < added.length; j++) scan(added[j]);
            }
          }).observe(node, { childList: true, subtree: true });
        } catch (e) {}
      };
      mk.method(E, 'attachShadow', function (orig) {
        return function () {
          var root = orig.apply(this, arguments);
          try {
            if (!hosts) hosts = new WeakMap();
            hosts.set(this, root);
            watch(root);
          } catch (e) {}
          return root;
        };
      });
      // Markup given as text.
      var parsing = function (where) {
        return function (orig) {
          return function () {
            var parent = null;
            try { parent = where === 'parent' ? this.parentNode : this; } catch (e) {}
            var r = orig.apply(this, arguments);
            scan(parent);
            return r;
          };
        };
      };
      mk.method(E, 'insertAdjacentHTML', parsing('parent'));
      mk.method(E, 'setHTMLUnsafe', parsing('self'));
      mk.accessor(E, 'innerHTML', null, parsing('self'));
      mk.accessor(E, 'outerHTML', null, parsing('parent'));
      if (w.ShadowRoot) {
        mk.accessor(w.ShadowRoot.prototype, 'innerHTML', null, parsing('self'));
        mk.method(w.ShadowRoot.prototype, 'setHTMLUnsafe', parsing('self'));
      }
      var writing = function (orig) {
        return function () {
          var r = orig.apply(this, arguments);
          try { scan(this.documentElement); } catch (e) {}
          return r;
        };
      };
      if (w.Document) {
        mk.method(w.Document.prototype, 'write', writing);
        mk.method(w.Document.prototype, 'writeln', writing);
      }
      // Frames written in the page's own markup arrive through the parser.
      try {
        if (w.MutationObserver && w.document) {
          watch(w.document);
          scan(w.document.documentElement);
        }
      } catch (e) {}
    };

    // ---- fingerprint noise ---------------------------------------------------------------------

    var hash = function (s) {
      var h = 2166136261;
      for (var i = 0; i < s.length; i++) h = Math.imul(h ^ s.charCodeAt(i), 16777619);
      return h >>> 0;
    };
    /** Repeatable random numbers in [0, 1) for this profile and purpose. */
    var random = function (purpose) {
      var a = hash(CFG.seed + ':' + purpose);
      return function () {
        a = (a + 0x6D2B79F5) | 0;
        var t = Math.imul(a ^ (a >>> 15), 1 | a);
        t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
        return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
      };
    };
    var spotCache = {};
    /** The pixels of a w x h picture this profile disturbs: x, y, colour channel, bit. */
    var spots = function (wd, ht) {
      var id = wd + 'x' + ht, s = spotCache[id];
      if (s) return s;
      var n = Math.max(16, Math.min(20000, Math.floor(wd * ht / 50))), r = random('px' + id);
      s = new Int32Array(n * 4);
      for (var i = 0; i < n; i++) {
        s[i * 4] = Math.floor(r() * wd);
        s[i * 4 + 1] = Math.floor(r() * ht);
        s[i * 4 + 2] = Math.floor(r() * 3);
        s[i * 4 + 3] = r() < 0.5 ? 0 : 1;
      }
      var keys = Object.keys(spotCache);
      if (keys.length > 32) delete spotCache[keys[0]];
      return (spotCache[id] = s);
    };
    /**
     * Disturbs RGBA bytes `data` that show the rectangle (rx, ry, rw, rh) of a picture cw x ch.
     * Only the lowest bit of a few pixels changes, and only where the picture has detail (the
     * pixel differs from its neighbour): flat and transparent areas stay exactly as drawn.
     * A solid pixel changes in one colour. A see-through one, such as the smoothed edge of
     * text on an empty background, changes in its opacity, because a canvas does not keep
     * small colour changes of such pixels. Doing it twice gives the same result as once.
     */
    var disturb = function (data, rx, ry, rw, rh, cw, ch, flipped) {
      if (!(rw > 0 && rh > 0 && cw > 0 && ch > 0) || data.length < rw * rh * 4) return;
      var s = spots(cw, ch);
      for (var k = 0; k < s.length; k += 4) {
        var x = s[k] - rx, y = s[k + 1] - ry;
        if (x < 0 || y < 0 || x >= rw - 1 || y >= rh) continue;
        var i = ((flipped ? rh - 1 - y : y) * rw + x) * 4, c = s[k + 2], a = data[i + 3];
        if (a === 0) continue;
        if (data[i] === data[i + 4] && data[i + 1] === data[i + 5] && data[i + 2] === data[i + 6] && a === data[i + 7]) continue;
        if (a === 255) data[i + c] = (data[i + c] & 254) | s[k + 3];
        else data[i + 3] = ((a & 254) | s[k + 3]) || 1;
      }
    };
    /** Disturbs sound samples. `first` is the position of samples[0] in its channel. Silence stays silent. */
    var disturbSound = function (samples, first) {
      var seed = hash(CFG.seed + ':au');
      for (var i = 0; i < samples.length; i++) {
        var h = Math.imul((i + first) ^ seed, 2654435761) >>> 0;
        if ((h & 63) === 0) samples[i] = samples[i] * (1 + ((h >>> 8) % 2001 - 1000) * 1e-7);
      }
    };

    var noise = function (w, mk) {
      var C = w.HTMLCanvasElement && w.HTMLCanvasElement.prototype, X = w.CanvasRenderingContext2D && w.CanvasRenderingContext2D.prototype;
      if (C && X) {
        var getContext = C.getContext, drawImage = X.drawImage, getImageData = X.getImageData, putImageData = X.putImageData;
        /** A copy of the canvas with this profile's noise, to be exported in its place. */
        var copy = function (canvas) {
          try {
            var wd = canvas.width, ht = canvas.height;
            if (!wd || !ht || wd * ht > 4000000) return canvas;
            var c = w.document.createElement('canvas');
            c.width = wd;
            c.height = ht;
            var x = getContext.call(c, '2d');
            drawImage.call(x, canvas, 0, 0);
            var d = getImageData.call(x, 0, 0, wd, ht);
            disturb(d.data, 0, 0, wd, ht, wd, ht, false);
            putImageData.call(x, d, 0, 0);
            return c;
          } catch (e) {
            return canvas; // a canvas the page may not read: the built-in call reports that itself
          }
        };
        mk.method(C, 'toDataURL', function (orig) { return function () { return orig.apply(copy(this), arguments); }; });
        mk.method(C, 'toBlob', function (orig) { return function () { return orig.apply(copy(this), arguments); }; });
        mk.method(X, 'getImageData', function (orig) {
          return function (sx, sy, sw, sh) {
            var r = orig.apply(this, arguments);
            try {
              var c = this.canvas;
              disturb(r.data, Math.min(sx, sx + sw) | 0, Math.min(sy, sy + sh) | 0, r.width, r.height, c.width, c.height, false);
            } catch (e) {}
            return r;
          };
        });
      }
      ['WebGLRenderingContext', 'WebGL2RenderingContext'].forEach(function (cls) {
        mk.method(w[cls] && w[cls].prototype, 'readPixels', function (orig) {
          return function (x, y, wd, ht, format, type, pixels) {
            var r = orig.apply(this, arguments);
            try {
              // RGBA bytes, the form fingerprinting reads. Rows come bottom first.
              if (format === 6408 && type === 5121 && pixels && pixels.BYTES_PER_ELEMENT === 1 && typeof arguments[7] !== 'number') {
                disturb(pixels, x | 0, (this.drawingBufferHeight - (y | 0) - ht) | 0, wd, ht, this.drawingBufferWidth, this.drawingBufferHeight, true);
              }
            } catch (e) {}
            return r;
          };
        });
      });
      var A = w.AudioBuffer && w.AudioBuffer.prototype;
      if (A) {
        var done = new WeakMap();
        var channels = function (buffer) {
          var set = done.get(buffer);
          if (!set) done.set(buffer, (set = {}));
          return set;
        };
        mk.method(A, 'getChannelData', function (orig) {
          return function (channel) {
            var r = orig.apply(this, arguments);
            try {
              var set = channels(this);
              if (!set[channel]) {
                set[channel] = true;
                disturbSound(r, 0);
              }
            } catch (e) {}
            return r;
          };
        });
        mk.method(A, 'copyFromChannel', function (orig) {
          return function (destination, channel, start) {
            var r = orig.apply(this, arguments);
            try {
              if (!channels(this)[channel]) disturbSound(destination, start > 0 ? start | 0 : 0);
            } catch (e) {}
            return r;
          };
        });
      }
      mk.method(w.AnalyserNode && w.AnalyserNode.prototype, 'getFloatFrequencyData', function (orig) {
        return function (array) {
          var r = orig.apply(this, arguments);
          try { disturbSound(array, 0); } catch (e) {}
          return r;
        };
      });
    };

    // ---- clock ---------------------------------------------------------------------------------

    var clock = function (w, mk) {
      var ND = w.Date, NI = w.Intl.DateTimeFormat, P = ND.prototype, def = mk.def;
      var fmt = new NI('en-US', { timeZone: TZ, hourCycle: 'h23', era: 'short', year: 'numeric', month: 'numeric', day: 'numeric', hour: 'numeric', minute: 'numeric', second: 'numeric' });
      var nameFmt = new NI(undefined, { timeZone: TZ, timeZoneName: 'long' });
      var time = P.getTime, setTime = P.setTime;
      var og = { y: P.getFullYear, mo: P.getMonth, d: P.getDate, h: P.getHours, mi: P.getMinutes, s: P.getSeconds, ms: P.getMilliseconds };
      var ogLocale = { toLocaleString: P.toLocaleString, toLocaleDateString: P.toLocaleDateString, toLocaleTimeString: P.toLocaleTimeString };
      var DAY = 86400000, MAX = 8.64e15;

      var lastT = NaN, lastO = NaN;
      /** Milliseconds to add to instant t to get the wall clock in TZ. */
      function off(t) {
        if (t !== t || Math.abs(t) > MAX) return NaN;
        if (t === lastT) return lastO;
        var parts = fmt.formatToParts(t), o = {};
        for (var i = 0; i < parts.length; i++) o[parts[i].type] = parts[i].value;
        var y = +o.year;
        if (o.era && /^b/i.test(o.era)) y = 1 - y;
        var u = new ND(0);
        u.setUTCFullYear(y, o.month - 1, +o.day);
        u.setUTCHours(+o.hour % 24, +o.minute, +o.second, 0);
        lastT = t;
        lastO = u.getTime() - Math.floor(t / 1000) * 1000;
        return lastO;
      }

      /** The wall clock of instant t in TZ, held in the UTC fields of a Date. */
      function wall(t) { return new ND(t + off(t)); }

      /** The instant at which the wall clock in TZ reads W. Skipped and repeated hours follow the rules of Date. */
      function instant(W) {
        if (W !== W || Math.abs(W) > MAX + DAY) return NaN;
        var before = off(W - DAY), after = off(W + DAY);
        if (before !== before) before = after;
        if (after !== after) after = before;
        if (before !== before) return NaN;
        var a = W - before, b = W - after;
        var okA = off(a) === before, okB = off(b) === after;
        if (okA && okB) return Math.min(a, b);
        if (okA) return a;
        if (okB) return b;
        return a;
      }

      function hasZone(s) {
        return /(?:Z|GMT|UTC?|[+-]\d{2}:?\d{2}|\b[ECMP][SD]T)\s*(?:\([^)]*\))?\s*$/i.test(s) || /^\s*[+-]?\d{4,6}(?:-\d{2}(?:-\d{2})?)?\s*$/.test(s);
      }

      function parse(s) {
        s = String(s);
        var t = ND.parse(s);
        if (t !== t || hasZone(s)) return t;
        // Text without a zone was read as device time. Take the wall clock it named and place it in TZ.
        var n = new ND(t), u = new ND(0);
        u.setUTCFullYear(og.y.call(n), og.mo.call(n), og.d.call(n));
        u.setUTCHours(og.h.call(n), og.mi.call(n), og.s.call(n), og.ms.call(n));
        return instant(u.getTime());
      }

      function D() {
        if (!new.target) return new D().toString();
        var a = arguments, n = a.length;
        if (n === 0) return Reflect.construct(ND, [], new.target);
        if (n === 1) {
          var v = a[0];
          if (v instanceof ND) return Reflect.construct(ND, [time.call(v)], new.target);
          if (v !== null && (typeof v === 'object' || typeof v === 'function')) {
            var p = v[Symbol.toPrimitive];
            if (typeof p === 'function') v = p.call(v, 'default');
            else {
              var r = v.valueOf();
              v = r !== null && typeof r === 'object' ? v.toString() : r;
            }
          }
          return Reflect.construct(ND, [typeof v === 'string' ? parse(v) : v], new.target);
        }
        return Reflect.construct(ND, [instant(ND.UTC.apply(null, a))], new.target);
      }
      mk.mask(D, 'Date', 7);
      D.prototype = P;
      Object.defineProperty(D, 'prototype', { writable: false });
      Object.defineProperty(D, 'now', { value: ND.now, writable: true, enumerable: false, configurable: true });
      Object.defineProperty(D, 'UTC', { value: ND.UTC, writable: true, enumerable: false, configurable: true });
      def(D, 'parse', function (s) { return parse(s); }, 1);
      Object.defineProperty(P, 'constructor', { value: D, writable: true, enumerable: false, configurable: true });

      function getter(name, read) {
        def(P, name, function () {
          var t = time.call(this);
          return t !== t ? NaN : read(wall(t), t);
        }, 0);
      }
      getter('getFullYear', function (x) { return x.getUTCFullYear(); });
      getter('getYear', function (x) { return x.getUTCFullYear() - 1900; });
      getter('getMonth', function (x) { return x.getUTCMonth(); });
      getter('getDate', function (x) { return x.getUTCDate(); });
      getter('getDay', function (x) { return x.getUTCDay(); });
      getter('getHours', function (x) { return x.getUTCHours(); });
      getter('getMinutes', function (x) { return x.getUTCMinutes(); });
      getter('getSeconds', function (x) { return x.getUTCSeconds(); });
      getter('getMilliseconds', function (x) { return x.getUTCMilliseconds(); });
      getter('getTimezoneOffset', function (x, t) { var m = -off(t) / 60000; return m < 0 ? Math.ceil(m) : Math.floor(m); });

      function setter(name, utcName, length, fromZero) {
        var utc = P[utcName];
        def(P, name, function () {
          var t = time.call(this);
          if (t !== t) {
            if (!fromZero) {
              // An invalid date stays invalid, but the arguments are still converted, as the built-in does.
              for (var i = 0; i < arguments.length; i++) +arguments[i];
              return NaN;
            }
            var z = new ND(0);
            utc.apply(z, arguments);
            return setTime.call(this, instant(z.getTime()));
          }
          var x = wall(t);
          utc.apply(x, arguments);
          return setTime.call(this, instant(x.getTime()));
        }, length);
      }
      setter('setFullYear', 'setUTCFullYear', 3, true);
      setter('setMonth', 'setUTCMonth', 2);
      setter('setDate', 'setUTCDate', 1);
      setter('setHours', 'setUTCHours', 4);
      setter('setMinutes', 'setUTCMinutes', 3);
      setter('setSeconds', 'setUTCSeconds', 2);
      setter('setMilliseconds', 'setUTCMilliseconds', 1);
      def(P, 'setYear', function (y) {
        var t = time.call(this);
        y = +y;
        if (y !== y) return setTime.call(this, NaN);
        var whole = y < 0 ? Math.ceil(y) : Math.floor(y);
        if (whole >= 0 && whole <= 99) whole += 1900;
        var x = t !== t ? new ND(0) : wall(t);
        x.setUTCFullYear(whole);
        return setTime.call(this, instant(x.getTime()));
      }, 1);

      var DAYS = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'];
      var MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
      function two(n) { return (n < 10 ? '0' : '') + n; }
      function datePart(x) {
        var y = x.getUTCFullYear(), sign = y < 0 ? '-' : '';
        y = String(Math.abs(y));
        while (y.length < 4) y = '0' + y;
        return DAYS[x.getUTCDay()] + ' ' + MONTHS[x.getUTCMonth()] + ' ' + two(x.getUTCDate()) + ' ' + sign + y;
      }
      function longName(t) {
        var parts = nameFmt.formatToParts(t);
        for (var i = 0; i < parts.length; i++) if (parts[i].type === 'timeZoneName') return parts[i].value;
        return '';
      }
      function fallbackName(name) { return name === '' || /^(GMT|UTC)(?:[+\-\u2212]|$)/.test(name); }
      /** Whether the clock in TZ is on summer time at t: ahead of the smallest offset of that year. */
      var lowest = {};
      function summer(t) {
        var y = new ND(t).getUTCFullYear(), low = lowest[y];
        if (low === undefined) {
          low = Infinity;
          for (var m = 0; m < 12; m++) low = Math.min(low, off(ND.UTC(y, m, 15)));
          lowest[y] = low;
        }
        return off(t) > low;
      }
      // Date names a zone with one of two fixed names, its standard and its summer name, whatever the
      // year. Intl instead gives the name in use at that date, so the two fixed names are taken from recent years.
      var names = {};
      function fixedName(isSummer) {
        if (names[isSummer] !== undefined) return names[isSummer];
        var found = '';
        for (var y = new ND(ND.now()).getUTCFullYear(); y >= 1970 && !found; y--) {
          for (var m = 0; m < 12 && !found; m++) {
            var t = ND.UTC(y, m, 15);
            if (summer(t) === isSummer && !fallbackName(longName(t))) found = longName(t);
          }
        }
        return (names[isSummer] = found);
      }
      function timePart(x, t) {
        var o = off(t), m = Math.floor(Math.abs(o) / 60000);
        var name = fixedName(summer(t)) || longName(t);
        return two(x.getUTCHours()) + ':' + two(x.getUTCMinutes()) + ':' + two(x.getUTCSeconds()) +
          ' GMT' + (o < 0 ? '-' : '+') + two(Math.floor(m / 60)) + two(m % 60) + ' (' + name + ')';
      }
      function text(name, write) {
        def(P, name, function () {
          var t = time.call(this);
          return t !== t ? 'Invalid Date' : write(wall(t), t);
        }, 0);
      }
      text('toString', function (x, t) { return datePart(x) + ' ' + timePart(x, t); });
      text('toDateString', function (x) { return datePart(x); });
      text('toTimeString', function (x, t) { return timePart(x, t); });

      /** The caller's formatting options, with TZ where no zone was asked for. */
      function zoned(options) {
        if (options === undefined) return { timeZone: TZ };
        var o = Object(options);
        if (o.timeZone !== undefined) return options;
        var copy = Object.create(Object.getPrototypeOf(o));
        Object.getOwnPropertyNames(o).forEach(function (k) { copy[k] = o[k]; });
        copy.timeZone = TZ;
        return copy;
      }
      ['toLocaleString', 'toLocaleDateString', 'toLocaleTimeString'].forEach(function (name) {
        var original = ogLocale[name];
        def(P, name, function (locales, options) {
          return original.call(this, locales, zoned(options));
        }, 0);
      });

      function F(locales, options) {
        return Reflect.construct(NI, [locales, zoned(options)], new.target || F);
      }
      mk.mask(F, 'DateTimeFormat', 0);
      F.prototype = NI.prototype;
      Object.defineProperty(F, 'prototype', { writable: false });
      def(F, 'supportedLocalesOf', function (locales, options) { return NI.supportedLocalesOf(locales, options); }, 1);
      Object.defineProperty(NI.prototype, 'constructor', { value: F, writable: true, enumerable: false, configurable: true });
      Object.defineProperty(w.Intl, 'DateTimeFormat', { value: F, writable: true, enumerable: false, configurable: true });

      Object.defineProperty(w, 'Date', { value: D, writable: true, enumerable: false, configurable: true });
    };

    install(SELF);
  } catch (e) {
    // Never break a page over this.
  }
})
