// Runs the scripts Prisma puts into pages for downloads (Downloads.HOOK_JS, pageScript,
// postedScript, blobScript) in a JavaScript engine, against a small stand-in for a page.
// The scripts are the exact text the app builds: DownloadTest writes them to app/build/js.
'use strict';
const fs = require('fs'), path = require('path'), vm = require('vm');
const dir = path.join(__dirname, '..', 'app', 'build', 'js');
if (!fs.existsSync(path.join(dir, 'hook.js'))) {
  console.log('download scripts: skipped, run the Robolectric tests first');
  process.exit(0);
}
const read = (n) => fs.readFileSync(path.join(dir, n), 'utf8');
const failures = [];
let checks = 0;
const check = (what, ok) => { checks++; if (!ok) failures.push(what); };
// The same script for another address. The app writes addresses as quoted strings with "/" escaped.
const swap = (script, from, to) => {
  const quoted = JSON.stringify(from).replace(/\//g, '\\/');
  if (!script.includes(quoted)) throw new Error('address ' + from + ' not found in script');
  return script.split(quoted).join(JSON.stringify(to));
};

function page() {
  const listeners = {};
  const calls = { fetch: [], bridge: [] };
  class HTMLAnchorElement { click() {} }
  class HTMLFormElement {
    constructor(attrs, fields) { this._attrs = attrs; this._fields = fields; this.submitted = 0; }
    getAttribute(n) { return n in this._attrs ? this._attrs[n] : null; }
    submit() { this.submitted++; }
  }
  // An input named "action" or "method" hides the form's own property of that name in a real page.
  Object.defineProperty(HTMLFormElement.prototype, 'action', { get() { return { nodeType: 1 }; } });
  Object.defineProperty(HTMLFormElement.prototype, 'method', { get() { return { nodeType: 1 }; } });
  class FormData {
    constructor(form, submitter) {
      this._pairs = form._fields.map((p) => p.slice());
      if (submitter && submitter._name) this._pairs.push([submitter._name, submitter._value]);
    }
    [Symbol.iterator]() { return this._pairs[Symbol.iterator](); }
  }
  class FileReader {
    readAsDataURL(blob) {
      blob.arrayBuffer().then((b) => { this.result = 'data:' + blob.type + ';base64,' + Buffer.from(b).toString('base64'); this.onload(); }, () => this.onerror());
    }
  }
  const sandbox = {
    document: { addEventListener(type, fn) { (listeners[type] = listeners[type] || []).push(fn); } },
    location: { href: 'https://site.example/settings/security' },
    URL, URLSearchParams, Blob, Map, HTMLAnchorElement, HTMLFormElement, FormData, FileReader,
    PrismaDl: {
      begin(t, type, size, name) { calls.bridge.push(['begin', t, type, size, name]); },
      chunk(t, b64) { calls.bridge.push(['chunk', t, b64]); },
      end(t, error) { calls.bridge.push(['end', t, error]); if (sandbox._done) sandbox._done(); },
    },
    fetch(u, o) { calls.fetch.push([u, o]); return Promise.resolve(sandbox._answer(u, o)); },
  };
  sandbox.window = sandbox;
  vm.createContext(sandbox);
  return {
    w: sandbox, calls, HTMLFormElement,
    run: (code) => vm.runInContext(code, sandbox),
    fire: (type, e) => (listeners[type] || []).forEach((fn) => fn(e)),
    finished: () => new Promise((resolve) => { sandbox._done = resolve; }),
  };
}

(async () => {
  const HOOK = read('hook.js'), PAGE = read('page.js'), POSTED = read('posted.js'), BLOB = read('blob.js');
  const URL1 = 'https://site.example/export', OTHER = 'https://site.example/other';
  const bytes = Buffer.alloc(1000000);
  for (let i = 0; i < bytes.length; i++) bytes[i] = (i * 31 + 7) & 255;
  const sent = (calls) => Buffer.concat(calls.bridge.filter((c) => c[0] === 'chunk').map((c) => Buffer.from(c[2], 'base64')));

  // A POST form whose answer is a file: remembered, and sent again by the page as it was.
  {
    const p = page();
    p.run(HOOK);
    check('running the hook twice is harmless', (() => { try { p.run(HOOK); return true; } catch (e) { return false; } })());
    check('nothing posted yet', p.run(POSTED) === false);
    const form = new p.HTMLFormElement({ action: '/export', method: 'POST' }, [['authenticity_token', 'a b&c'], ['kind', 'codes']]);
    p.fire('submit', { target: form, submitter: { _name: 'commit', _value: 'Download', getAttribute: () => null } });
    check('the form is remembered under its full address', p.w.__prismaForm && p.w.__prismaForm.u === URL1);
    check('posted to this address', p.run(POSTED) === true);
    check('not posted to another address', p.run(swap(POSTED, URL1, OTHER)) === false);
    p.w._answer = () => ({ ok: true, status: 200, blob: () => Promise.resolve(new Blob([bytes], { type: 'text/plain' })) });
    const done = p.finished();
    p.run(PAGE);
    await done;
    const [u, o] = p.calls.fetch[0];
    check('the page fetches the address', u === URL1);
    check('with POST, the page\'s cookies and the same fields: ' + String(o.body), o.method === 'POST' && o.credentials === 'include' &&
      String(o.body) === 'authenticity_token=a+b%26c&kind=codes&commit=Download');
    check('the file is announced with its size', p.calls.bridge[0][0] === 'begin' && p.calls.bridge[0][1] === 'TOKEN' && p.calls.bridge[0][2] === 'text/plain' && p.calls.bridge[0][3] === '1000000');
    check('and arrives whole, in pieces', sent(p.calls).equals(bytes) && p.calls.bridge.filter((c) => c[0] === 'chunk').length === 3);
    const last = p.calls.bridge[p.calls.bridge.length - 1];
    check('and is closed without an error', last[0] === 'end' && last[1] === 'TOKEN' && last[2] === '');
  }
  // A file upload form is sent again as the same form data, not flattened to text.
  {
    const p = page();
    p.run(HOOK);
    const form = new p.HTMLFormElement({ action: URL1, method: 'post', enctype: 'multipart/form-data' }, [['a', '1']]);
    p.fire('submit', { target: form, submitter: null });
    p.w._answer = () => ({ ok: true, status: 200, blob: () => Promise.resolve(new Blob(['x'])) });
    const done = p.finished();
    p.run(PAGE);
    await done;
    check('multipart form data is passed on as it is', p.calls.fetch[0][1].body === p.w.__prismaForm.d);
  }
  // form.submit() called by script, the submit button's own address and method, and GET forms.
  {
    const p = page();
    p.run(HOOK);
    const form = new p.HTMLFormElement({ action: '/export', method: 'post' }, [['a', '1']]);
    form.submit();
    check('form.submit() still submits', form.submitted === 1);
    check('and is remembered', p.run(POSTED) === true);
    const viaButton = new p.HTMLFormElement({ action: '/elsewhere', method: 'get' }, []);
    const attrs = { formaction: '/other', formmethod: 'POST' };
    p.fire('submit', { target: viaButton, submitter: { getAttribute: (n) => attrs[n] || null } });
    check('the button\'s address and method win over the form\'s', p.run(swap(POSTED, URL1, OTHER)) === true && p.run(POSTED) === false);
    p.fire('submit', { target: new p.HTMLFormElement({ action: '/other' }, [['q', 'x']]), submitter: null });
    check('a GET form is not remembered, and forgets the one before', p.run(swap(POSTED, URL1, OTHER)) === false);
    check('a target that is not a form does not throw', (() => { try { p.fire('submit', { target: null }); p.fire('submit', { target: {} }); return true; } catch (e) { return false; } })());
  }
  // No form was posted: a plain fetch with the page's cookies. What the site answers is reported.
  {
    const p = page();
    p.run(HOOK);
    p.w._answer = () => ({ ok: false, status: 404, blob: () => Promise.resolve(new Blob([])) });
    let done = p.finished();
    p.run(PAGE);
    await done;
    const o = p.calls.fetch[0][1];
    check('a plain fetch carries the page\'s cookies and no method', o.credentials === 'include' && o.method === undefined && o.body === undefined);
    check('a refusal is reported with its status', JSON.stringify(p.calls.bridge) === JSON.stringify([['end', 'TOKEN', 'server menjawab 404']]));
    p.calls.bridge.length = 0;
    p.w.fetch = () => Promise.reject(new TypeError('Failed to fetch'));
    done = p.finished();
    p.run(PAGE);
    await done;
    check('a fetch the browser blocks is reported', JSON.stringify(p.calls.bridge) === JSON.stringify([['end', 'TOKEN', 'Failed to fetch']]));
  }
  // Blob links still work after the hook grew.
  {
    const p = page();
    p.run(HOOK);
    p.w._blob = new Blob([bytes.subarray(0, 5000)], { type: 'application/pdf' });
    const made = p.run('URL.createObjectURL(_blob)');
    const done = p.finished();
    p.run(swap(BLOB, 'blob:https://site.example/1', made));
    await done;
    check('a blob link is read from what the hook kept', p.calls.fetch.length === 0 && sent(p.calls).equals(bytes.subarray(0, 5000)) && p.calls.bridge[0][2] === 'application/pdf');
  }

  if (failures.length) {
    console.log('download scripts: FAILED\n  ' + failures.join('\n  '));
    process.exit(1);
  }
  console.log('download scripts: ok, ' + checks + ' checks');
})().catch((e) => { console.log('download scripts: FAILED\n  ' + (e && e.stack || e)); process.exit(1); });
