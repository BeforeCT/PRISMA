(function (TZ) {
  // Makes the page see the clock of time zone TZ instead of the device's.
  // Runs before the page's own scripts in every frame. It covers Date and
  // Intl.DateTimeFormat. It does not reach web workers, and a page that looks
  // for tampering can still find it. Checked against a real clock set to TZ by
  // tools/tz_shim_test.js.
  'use strict';
  try {
    var ND = Date, NI = Intl.DateTimeFormat, P = ND.prototype;
    var fmt, nameFmt;
    try {
      fmt = new NI('en-US', { timeZone: TZ, hourCycle: 'h23', era: 'short', year: 'numeric', month: 'numeric', day: 'numeric', hour: 'numeric', minute: 'numeric', second: 'numeric' });
      nameFmt = new NI(undefined, { timeZone: TZ, timeZoneName: 'long' });
    } catch (e) {
      return; // a zone this WebView does not know: leave the page alone
    }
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
      var n = new ND(t), w = new ND(0);
      w.setUTCFullYear(og.y.call(n), og.mo.call(n), og.d.call(n));
      w.setUTCHours(og.h.call(n), og.mi.call(n), og.s.call(n), og.ms.call(n));
      return instant(w.getTime());
    }

    // Wrapped functions describe themselves the way built-in ones do.
    var masks = new WeakMap(), fnToString = Function.prototype.toString;
    function mask(f, name, length) {
      masks.set(f, 'function ' + name + '() { [native code] }');
      Object.defineProperty(f, 'name', { value: name, configurable: true });
      if (length !== undefined) Object.defineProperty(f, 'length', { value: length, configurable: true });
      return f;
    }
    Function.prototype.toString = mask(function () {
      var m = masks.get(this);
      return m !== undefined ? m : fnToString.call(this);
    }, 'toString', 0);
    function def(target, name, f, length) {
      Object.defineProperty(target, name, { value: mask(f, name, length), writable: true, enumerable: false, configurable: true });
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
    mask(D, 'Date', 7);
    D.prototype = P;
    Object.defineProperty(D, 'prototype', { writable: false });
    def(D, 'now', ND.now, 0);
    def(D, 'UTC', ND.UTC, 7);
    masks.set(ND.now, fnToString.call(ND.now));
    masks.set(ND.UTC, fnToString.call(ND.UTC));
    def(D, 'parse', function (s) { return parse(s); }, 1);
    Object.defineProperty(P, 'constructor', { value: D, writable: true, enumerable: false, configurable: true });

    function getter(name, read) {
      def(P, name, function () {
        var t = time.call(this);
        return t !== t ? NaN : read(wall(t), t);
      }, 0);
    }
    getter('getFullYear', function (w) { return w.getUTCFullYear(); });
    getter('getYear', function (w) { return w.getUTCFullYear() - 1900; });
    getter('getMonth', function (w) { return w.getUTCMonth(); });
    getter('getDate', function (w) { return w.getUTCDate(); });
    getter('getDay', function (w) { return w.getUTCDay(); });
    getter('getHours', function (w) { return w.getUTCHours(); });
    getter('getMinutes', function (w) { return w.getUTCMinutes(); });
    getter('getSeconds', function (w) { return w.getUTCSeconds(); });
    getter('getMilliseconds', function (w) { return w.getUTCMilliseconds(); });
    getter('getTimezoneOffset', function (w, t) { var m = -off(t) / 60000; return m < 0 ? Math.ceil(m) : Math.floor(m); });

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
          t = 0;
          var z = new ND(0);
          utc.apply(z, arguments);
          return setTime.call(this, instant(z.getTime()));
        }
        var w = wall(t);
        utc.apply(w, arguments);
        return setTime.call(this, instant(w.getTime()));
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
      var w = t !== t ? new ND(0) : wall(t);
      w.setUTCFullYear(whole);
      return setTime.call(this, instant(w.getTime()));
    }, 1);

    var DAYS = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'];
    var MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
    function two(n) { return (n < 10 ? '0' : '') + n; }
    function datePart(w) {
      var y = w.getUTCFullYear(), sign = y < 0 ? '-' : '';
      y = String(Math.abs(y));
      while (y.length < 4) y = '0' + y;
      return DAYS[w.getUTCDay()] + ' ' + MONTHS[w.getUTCMonth()] + ' ' + two(w.getUTCDate()) + ' ' + sign + y;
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
    function timePart(w, t) {
      var o = off(t), m = Math.floor(Math.abs(o) / 60000);
      var name = fixedName(summer(t)) || longName(t);
      return two(w.getUTCHours()) + ':' + two(w.getUTCMinutes()) + ':' + two(w.getUTCSeconds()) +
        ' GMT' + (o < 0 ? '-' : '+') + two(Math.floor(m / 60)) + two(m % 60) + ' (' + name + ')';
    }
    function text(name, write) {
      def(P, name, function () {
        var t = time.call(this);
        return t !== t ? 'Invalid Date' : write(wall(t), t);
      }, 0);
    }
    text('toString', function (w, t) { return datePart(w) + ' ' + timePart(w, t); });
    text('toDateString', function (w) { return datePart(w); });
    text('toTimeString', function (w, t) { return timePart(w, t); });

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
    mask(F, 'DateTimeFormat', 0);
    F.prototype = NI.prototype;
    Object.defineProperty(F, 'prototype', { writable: false });
    def(F, 'supportedLocalesOf', function (locales, options) { return NI.supportedLocalesOf(locales, options); }, 1);
    Object.defineProperty(NI.prototype, 'constructor', { value: F, writable: true, enumerable: false, configurable: true });
    Object.defineProperty(Intl, 'DateTimeFormat', { value: F, writable: true, enumerable: false, configurable: true });

    Object.defineProperty(globalThis, 'Date', { value: D, writable: true, enumerable: false, configurable: true });
  } catch (e) {
    // Never break a page over this.
  }
})
