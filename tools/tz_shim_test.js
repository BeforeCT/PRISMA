// Checks the clock part of the page script (app/src/main/assets/guard.js) against real clocks.
// Run from the project folder: node tools/tz_shim_test.js
//
// For each target zone, one Node process runs with its clock set to another
// zone (the "device") and the script loaded, and a second process runs with
// its clock really set to the target zone and no script. Both answer the same
// list of questions about dates; every answer has to match.
//
// This is the same JavaScript engine as WebView's, so it tests the arithmetic.
// It does not test that WebView injects the script; that is seen on a phone.
const { execFileSync } = require('child_process');
const path = require('path');

const SHIM = path.join(__dirname, '..', 'app/src/main/assets/guard.js');

if (process.argv[2] === 'child') {
  const zone = process.argv[3];
  if (zone) (0, eval)(require('fs').readFileSync(SHIM, 'utf8'))({ key: 'test', tz: zone }); // eslint-disable-line no-eval
  const out = [];
  const say = (label, f) => { let v; try { v = f(); } catch (e) { v = 'throws ' + e.constructor.name; } out.push(label + ' => ' + (typeof v === 'number' && v !== v ? 'NaN' : JSON.stringify(v))); };
  const describe = (d) => [d.getTime(), d.getFullYear(), d.getMonth(), d.getDate(), d.getDay(), d.getHours(), d.getMinutes(), d.getSeconds(), d.getMilliseconds(),
    d.getTimezoneOffset(), d.getYear(), d.toString(), d.toDateString(), d.toTimeString(), d.toLocaleString('en-US'), d.toLocaleDateString('de-DE'),
    d.toLocaleTimeString('en-GB', { timeZoneName: 'short' }), d.toLocaleString('en-US', { timeZone: 'Asia/Tokyo' }), String(d), d + '', `${d}`, d.toISOString(), JSON.stringify(d)];

  // Instants: a fixed pseudo-random spread over 1930..2037, plus the minutes around every offset change of the last decades.
  let seed = 12345;
  const rnd = () => (seed = (seed * 1103515245 + 12345) % 2147483648) / 2147483648;
  const instants = [0, 1, -1, 86399999, 1700000000000, 1e12, -1e12, 951782400000];
  // Up to 2037: for later years V8 itself names the zone by a different rule (it reuses an earlier, equivalent year).
  for (let i = 0; i < 400; i++) instants.push(Math.floor(-1.26e12 + rnd() * 3.38e12));
  for (let y = 1996; y <= 2032; y += 2) for (let m = 0; m < 12; m++) for (const dd of [1, 8, 15, 22, 29]) for (const h of [0, 2, 4, 14]) instants.push(Date.UTC(y, m, dd, h, 30));
  for (const t of instants) say('instant ' + t, () => describe(new Date(t)));

  // Wall-clock input: every hour and half hour of the days on which clocks commonly change, and ordinary days.
  for (const y of [2007, 2021, 2024, 2026]) {
    for (const [m, days] of [[0, [1, 31]], [1, [15, 28, 29]], [2, [7, 8, 9, 10, 14, 27, 28, 29, 30, 31]], [3, [1, 2, 3, 4, 5, 6, 7]], [5, [21]], [8, [24, 25, 26, 27, 28, 29, 30]],
      [9, [1, 2, 3, 4, 5, 6, 7, 25, 26, 27, 28, 29, 30, 31]], [10, [1, 2, 3, 4, 5, 6, 7, 8]], [11, [29, 30, 31]]]) {
      for (const d of days) for (let h = 0; h < 24; h++) for (const mi of [0, 30]) say(`wall ${y}-${m + 1}-${d} ${h}:${mi}`, () => describe(new Date(y, m, d, h, mi, 7, 5)).slice(0, 12));
    }
  }
  say('components short', () => [new Date(2024, 0).getTime(), new Date(99, 11, 31).getTime(), new Date(2024, 14, 40, 30, 70, 70, 1001).getTime(), new Date(2024, 0, 1, NaN).getTime()]);

  // Setters, in chains, across month ends and clock changes.
  const setters = [['setHours', [2, 30]], ['setHours', [26]], ['setMinutes', [90, 61]], ['setSeconds', [3600]], ['setMilliseconds', [-1]], ['setDate', [0]], ['setDate', [31]],
    ['setMonth', [2, 10]], ['setMonth', [10, 3]], ['setMonth', [13]], ['setFullYear', [2021, 2, 14]], ['setFullYear', [2000]], ['setYear', [99]], ['setYear', [2031]], ['setHours', [NaN]]];
  for (const start of [Date.UTC(2021, 2, 14, 6, 15, 30, 250), Date.UTC(2024, 9, 27, 0, 59), Date.UTC(2023, 0, 31, 12), Date.UTC(2020, 1, 29, 23, 59, 59, 999), 1700000000000]) {
    for (const [name, args] of setters) say(`${name}(${args}) on ${start}`, () => { const d = new Date(start); const r = d[name](...args); return [r, d.getTime(), d.toString()]; });
    say('setter chain on ' + start, () => { const d = new Date(start); d.setMonth(2); d.setDate(14); d.setHours(2, 30, 0, 0); d.setMinutes(d.getMinutes() + 45); return [d.getTime(), d.toString()]; });
  }
  say('setters on invalid', () => { const d = new Date(NaN); return [d.setHours(1), d.setDate(3), d.setFullYear(2020), d.getTime(), new Date(NaN).setYear(80), new Date(NaN).toString(), new Date(NaN).getHours()]; });

  // Text. Without a zone it is wall-clock time; with one it is an instant.
  for (const s of ['2024-03-10T02:30:00', '2024-03-10T12:00', '2024-11-03T01:30:00.123', '2024-07-01 08:15:00', 'March 7, 2024 10:00', 'Mar 7 2024', '7 March 2024 23:59:59', '2024/12/25', '12/25/2024 6:00 PM',
    '2024-01-01', '2024-06', '2024', '2024-03-10T02:30:00Z', '2024-03-10T02:30:00+05:30', '2024-03-10T02:30:00-0800', 'Tue, 05 Mar 2024 10:00:00 GMT', 'Thu Dec 04 2026 13:01:00 GMT+0700 (Western Indonesia Time)',
    'Sat Jun 01 2024 00:00:00 GMT-0300', '2024-06-01T00:00:00 UTC', 'Jun 1 2024 10:00 EST', 'not a date', '']) {
    say('parse ' + s, () => [Date.parse(s), new Date(s).getTime(), new Date(s).toString()]);
  }
  say('round trip', () => { const d = new Date(2025, 5, 15, 10, 20, 30); return [new Date(d.toString()).getTime() === d.getTime(), new Date(String(d)).getHours(), Date.parse(d.toString()) === d.getTime()]; });

  // The shape of Date itself.
  say('shape', () => [typeof Date, Date.name, Date.length, typeof Date(), Date().length > 20, Date.prototype.constructor === Date, new Date() instanceof Date, Object.prototype.toString.call(new Date()),
    Object.getOwnPropertyNames(Date).sort(), Object.keys(Date), typeof Date.now(), Date.UTC(2020, 0, 1), Date.UTC.length, Date.parse.length, Date.now.name,
    Function.prototype.toString.call(Date), Function.prototype.toString.call(Date.prototype.getHours), Date.prototype.getHours.toString(), Date.prototype.setHours.length, Date.prototype.getHours.name,
    Function.prototype.toString.call(Function.prototype.toString), Function.prototype.toString.name, Date.prototype.toLocaleString.toString(), Date.parse.toString(), Date.now.toString(),
    Object.getOwnPropertyDescriptor(Date.prototype, 'getHours').enumerable, Object.getOwnPropertyDescriptor(globalThis, 'Date').enumerable, Object.getOwnPropertyDescriptor(Date, 'prototype').writable]);
  say('errors', () => { const r = []; for (const f of [() => Date.prototype.getHours.call({}), () => Date.prototype.toString.call(1), () => Date.prototype.setHours.call({}, 1), () => new Date(Symbol())]) { try { f(); r.push('no error'); } catch (e) { r.push(e.constructor.name); } } return r; });
  say('subclass', () => { class Mine extends Date { twice() { return this.getHours() * 2; } } const m = new Mine(2024, 0, 15, 9); return [m instanceof Mine, m instanceof Date, m.twice(), m.getTime(), Object.getPrototypeOf(m) === Mine.prototype]; });
  say('odd arguments', () => [new Date(new Date(1700000000000)).getTime(), new Date({ valueOf: () => 86400000 }).getTime(), new Date({ [Symbol.toPrimitive]: () => '2024-05-05T05:05:05' }).getTime(), new Date(null).getTime(),
    new Date(undefined).getTime(), new Date(true).getTime(), new Date('1700000000000').getTime(), new Date(1700000000000.9).getTime(), new Date(8.64e15).getTime(), new Date(8.64e15 + 1).getTime()]);

  // Intl.
  say('intl', () => { const t = 1719800000000; return [new Intl.DateTimeFormat().resolvedOptions().timeZone, Intl.DateTimeFormat().resolvedOptions().timeZone, new Intl.DateTimeFormat('en-US').format(t),
    new Intl.DateTimeFormat('en-GB', { dateStyle: 'full', timeStyle: 'long' }).format(t), new Intl.DateTimeFormat('en-US', { hour: 'numeric', timeZoneName: 'long' }).format(t),
    new Intl.DateTimeFormat('en-US', { timeZone: 'Asia/Kolkata', hour: 'numeric', minute: 'numeric' }).format(t), new Intl.DateTimeFormat('en-US', { timeZone: 'Asia/Kolkata' }).resolvedOptions().timeZone,
    Intl.DateTimeFormat.name, Intl.DateTimeFormat.length, Intl.DateTimeFormat.supportedLocalesOf(['en-US', 'xx']), new Intl.DateTimeFormat() instanceof Intl.DateTimeFormat,
    Intl.DateTimeFormat.prototype.constructor === Intl.DateTimeFormat, Function.prototype.toString.call(Intl.DateTimeFormat), new Intl.DateTimeFormat('en-US', { hour: 'numeric' }).formatToParts(t).map((p) => p.value).join('|'),
    new Intl.DateTimeFormat('en-US').formatRange(t, t + 4e8), Object.getOwnPropertyNames(Intl.DateTimeFormat).sort()]; });
  process.stdout.write(out.join('\n'));
} else {
  main();
}

function main() {

const run = (clock, zone) => execFileSync(process.execPath, [__filename, 'child', zone || ''], { env: { ...process.env, TZ: clock, LANG: 'en_US.UTF-8', LC_ALL: 'en_US.UTF-8' }, maxBuffer: 1 << 28 }).toString().split('\n');
const devices = ['Asia/Jakarta', 'Asia/Jayapura', 'UTC'];
const targets = ['America/Sao_Paulo', 'America/New_York', 'Europe/London', 'Europe/Berlin', 'Asia/Kolkata', 'Asia/Kathmandu', 'Australia/Lord_Howe', 'Pacific/Apia', 'America/St_Johns', 'Asia/Tokyo', 'Africa/Casablanca', 'UTC', 'Asia/Jakarta'];
// Before 1970 and after 2037 V8 picks the zone's name ("Standard" or "Summer") from a stand-in year, so the name
// in brackets there is an artefact that is not worth copying. The numbers and offsets are still compared.
const sane = (line) => {
  const m = /^instant (-?\d+) /.exec(line || '');
  return m && (+m[1] < 0 || +m[1] >= 2145916800000) ? line.replace(/ \([^)]*\)/g, '') : line;
};
let checks = 0, bad = 0, known = 0;
const where = {};
for (const target of targets) {
  const want = run(target, null).map(sane);
  // Every zone against a device in Jakarta; three of them also against other device clocks.
  for (const device of (['America/Sao_Paulo', 'America/New_York', 'Europe/Berlin'].includes(target) ? devices : devices.slice(0, 1))) {
    const got = run(device, target).map(sane);
    for (let i = 0; i < Math.max(want.length, got.length); i++) {
      checks++;
      if (want[i] !== got[i]) {
        // Known and accepted: in the few years in which a zone changed its standard offset (London 1968-71, Lord Howe
        // 1981, Casablanca 1984), the standard/summer name in brackets can differ. Numbers and offsets still have to match.
        const m = /^instant (\d+) /.exec(want[i] || '');
        const strip = (l) => String(l).replace(/ \([^)]*\)/g, '');
        if (m && +m[1] < 631152000000 && strip(want[i]) === strip(got[i])) { known++; continue; }
        const key = target + ' ' + String(want[i]).split(' ')[0];
        where[key] = (where[key] || 0) + 1;
        if (where[key] <= 2 && bad < 40) console.log(`MISMATCH target=${target} device=${device}\n  real: ${String(want[i]).slice(0, 600)}\n  shim: ${String(got[i]).slice(0, 600)}`);
        bad++;
      }
    }
  }
}
if (bad) console.log(JSON.stringify(where));
// A zone name the engine does not know must leave the page untouched.
const plain = run('Asia/Jakarta', null), unknown = run('Asia/Jakarta', 'Nowhere/Nothing');
checks++;
if (plain.join('\n') !== unknown.join('\n')) { bad++; console.log('MISMATCH an unknown zone changed the page'); }
if (bad) {
  console.log(`tz shim: FAILED ${bad} of ${checks} checks`);
  process.exit(1);
}
console.log(`tz shim: ok, ${checks} checks over ${targets.length} zones; ${known} known differences in a zone's bracketed name before 1990`);
}
