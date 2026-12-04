// Checks the script that removes WebRTC from pages of a proxied profile
// (Web.RTC_GUARD_JS in Db.kt). Run from the project folder: node tools/rtc_guard_test.js
//
// The script is taken from the Kotlin source, so this tests what ships. The
// page here is a stand-in: it shows that the script removes the constructors,
// reaches same-origin frames, leaves cross-origin frames alone and never
// throws. How a real WebView applies it is only seen on a device.
const fs = require('fs');
const path = require('path');

const kotlin = fs.readFileSync(path.join(__dirname, '..', 'app/src/main/java/app/lite/container/Db.kt'), 'utf8');
const start = kotlin.indexOf('const val RTC_GUARD_JS = ');
if (start < 0) throw new Error('RTC_GUARD_JS not found in Db.kt');
const end = kotlin.indexOf('\n}\n', start);
const js = [...kotlin.slice(start, end).matchAll(/"((?:[^"\\]|\\.)*)"/g)].map((m) => m[1]).join('');

function page() {
  return { RTCPeerConnection() {}, webkitRTCPeerConnection() {}, RTCDataChannel() {}, RTCIceCandidate() {}, fetch() {} };
}
const refuses = () => { throw new Error('SecurityError'); };
const crossOrigin = new Proxy({}, { defineProperty: refuses, set: refuses, get: refuses });

function HTMLIFrameElement(w) { this.w = w; }
Object.defineProperty(HTMLIFrameElement.prototype, 'contentWindow', { get() { return this.w; }, enumerable: true, configurable: true });
Object.defineProperty(HTMLIFrameElement.prototype, 'contentDocument', {
  get() { return this.w === crossOrigin ? null : { defaultView: this.w }; }, enumerable: true, configurable: true,
});
const run = (window, frameClass) => new Function('window', 'HTMLIFrameElement', js)(window, frameClass);

const failures = [];
const check = (what, ok) => { if (!ok) failures.push(what); };

const window = page();
run(window, HTMLIFrameElement);
check('RTCPeerConnection removed', window.RTCPeerConnection === undefined);
check('webkitRTCPeerConnection removed', window.webkitRTCPeerConnection === undefined);
check('RTCDataChannel removed', window.RTCDataChannel === undefined);
check('RTCIceCandidate removed', window.RTCIceCandidate === undefined);
check('other page functions kept', typeof window.fetch === 'function');
try { window.RTCPeerConnection = function () {}; } catch (e) { /* frozen */ }
check('page cannot put it back', window.RTCPeerConnection === undefined);
check('page cannot redefine it', (() => { try { Object.defineProperty(window, 'RTCPeerConnection', { value: 1 }); return false; } catch (e) { return true; } })());

const child = page();
check('frame reached through contentWindow', new HTMLIFrameElement(child).contentWindow.RTCPeerConnection === undefined);
const other = page();
new HTMLIFrameElement(other).contentDocument;
check('frame reached through contentDocument', other.RTCPeerConnection === undefined);
check('cross-origin frame does not throw', (() => {
  try { new HTMLIFrameElement(crossOrigin).contentWindow; new HTMLIFrameElement(crossOrigin).contentDocument; return true; } catch (e) { return false; }
})());
check('running twice does not throw', (() => { try { run(window, HTMLIFrameElement); return true; } catch (e) { return false; } })());
check('a page without frames does not throw', (() => { try { run({}, undefined); return true; } catch (e) { return false; } })());

if (failures.length) {
  console.log('rtc guard: FAILED ' + failures.join('; '));
  process.exit(1);
}
console.log('rtc guard: ok, 12 checks');
