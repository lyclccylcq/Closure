// Offline browser contract. Only a session explicitly requesting sync may read the test document.
const assert = require("node:assert/strict");
const vm = require("node:vm");
const fs = require("node:fs");
const path = require("node:path");
const load = (context, file) => vm.runInContext(fs.readFileSync(path.join(__dirname, file), "utf8"), context);
const href = "https://leetcode.cn/problems/two-sum/description/";
const endpoint = "chrome-extension://fixture/popup.html";
const origin = {id: "fixture", url: endpoint};
function signal() {
  const listeners = new Set();
  return {
    addListener: f => listeners.add(f),
    removeListener: f => listeners.delete(f),
    fire: (...args) => Array.from(listeners, f => f(...args))[0]
  };
}
function channel() {
  const messages = [];
  return {
    sender: origin, name: "practice", onMessage: signal(), onDisconnect: signal(), messages,
    postMessage: value => messages.push(value), disconnect() { this.closed = true; }
  };
}

function observer() {
  const handlers = {}, onConnect = signal(), port = channel();
  let callback, timer, focused = true;
  const addEventListener = (name, fn) => { handlers[name] = fn; };
  const window = {addEventListener};
  window.top = window;
  const ctx = vm.createContext({
    URL, AbortController, window, performance, location: {href}, setTimeout, clearTimeout,
    chrome: {runtime: {id: origin.id, onConnect}},
    setInterval(fn) { timer = fn; return 1; }, clearInterval() { timer = null; },
    document: {addEventListener, hasFocus: () => focused, hidden: false},
    Node: {TEXT_NODE: 3, ELEMENT_NODE: 1},
    MutationObserver: class {
      constructor(fn) { callback = fn; }
      observe() {} takeRecords() {} disconnect() {}
    }
  });
  load(ctx, "rules.js");
  const {problem} = ctx.practiceRules;
  assert.equal(problem(href + "?envType=study-plan-v2&envId=top-100-liked"), "two-sum");
  for (const rejected of [href.replace("cn", "cn.example.org"), href.replace("https", "http"),
       href.replace("problems", "contest/weekly/problems"), href.replace("description", "solutions"),
       href.replace("description", "submissions/1"), href + "?envType=contest", href + "#exam",
       href.replace("problems", "interview/problems"), href + "?unknown=value"]) {
    assert.equal(problem(rejected), null);
  }
  assert.equal(load(ctx, "observe.js"), "two-sum");
  onConnect.fire(port);
  port.onMessage.fire("two-sum");
  const input = {isTrusted: true, target: {closest: sel => sel.includes("code-editor")},
    get data() { throw new Error("editor content accessed"); }};
  handlers.input({isTrusted: false});
  handlers.input({isTrusted: true, target: {closest: sel => sel.includes(".cm-editor")}});
  handlers.input({isTrusted: true, target: {closest: () => true}});
  timer();
  assert.deepEqual(port.messages, ["ACTIVE"]);
  handlers.input(input); handlers.input(input);
  timer();
  const click = text => handlers.click({isTrusted: true, target: {closest: () => ({
    closest: () => false, textContent: text, childElementCount: 0, getAttribute: () => null
  })}});
  const result = (label, inEditor = false) => callback([{type: "characterData", addedNodes: [], target: {
    nodeType: 3, nodeValue: label, parentElement: {getClientRects: () => [1],
      closest: selector => selector.includes("tabpanel") || inEditor}
  }}]);
  click("运行"); result("通过");
  callback([{type: "characterData", addedNodes: [], target: {nodeType: 3,
    parentElement: {closest: () => true}, get nodeValue() {throw new Error("read code");}}}]);
  assert.deepEqual(port.messages, ["ACTIVE", "EDIT", "RUN"]);
  result("判题中..."); result("通过", true); result("解答错误"); result("解答错误");
  click("Run"); result("Running"); result("Accepted");
  click("提交"); result("判题中"); result("通过");
  assert.deepEqual(port.messages.slice(3), ["WRONG", "RUN", "SAMPLE_OK", "SUBMIT", "ACCEPTED"]);
  click("Run Code"); result("Pending"); handlers.input(input); timer(); result("Wrong Answer");
  assert.deepEqual(port.messages.slice(-2), ["RUN", "EDIT"]);
  focused = false; handlers.blur(); handlers.input(input);
  ctx.document.hidden = true; handlers.visibilitychange();
  assert.deepEqual(port.messages.slice(-2), ["BLUR", "HIDDEN"]);
  // A real caret, even before a single input event. No text, key or cursor value.
  const editorInput = {closest: s => s.includes(".monaco-editor"), matches: s => s.includes("textarea"),
    get value() { throw new Error("status-only read"); },
    get selectionStart() { throw new Error("unexpected selection"); }};
  ctx.document.activeElement = editorInput;
  const start = port.messages.length;
  handlers.focusin();
  ctx.document.hidden = false;
  focused = true;
  handlers.focus(); handlers.focusin(); timer(); timer();
  ctx.document.activeElement = {closest: () => true, matches: () => true}; // find widget / read only
  handlers.focusin();
  ctx.document.activeElement = {closest: () => false, matches: () => true}; // unrelated textbox
  handlers.focusin();
  ctx.document.activeElement = Object.assign(Object.create(editorInput), {
    matches: s => s.includes(".native-edit-context")
  });
  timer();
  focused = false; handlers.blur();
  focused = true; handlers.focus();
  ctx.document.activeElement = null;
  timer();
  assert.deepEqual(port.messages.slice(start).filter(x => x !== "TICK"), [
    "ACTIVE", "EDITOR_FOCUS", "EDITOR_BLUR", "EDITOR_FOCUS", "BLUR", "ACTIVE", "EDITOR_FOCUS", "EDITOR_BLUR"
  ]);
  ctx.location.href = href.replace("two-sum", "another");
  timer();
  assert.equal(port.closed, true);
  assert.equal(timer, null);
}

async function worker() {
  const host = channel(), content = channel(), incoming = signal(), updates = signal();
  const ctx = vm.createContext({
    importScripts: file => load(ctx, file), URL, setTimeout, clearTimeout,
    chrome: {
      runtime: {id: origin.id, onMessage: incoming, getURL: () => endpoint, connectNative: () => host},
      tabs: {query: async () => [{id: 7, active: true, url: href}],
        connect(id, target) { assert.equal(id, 7); assert.equal(target.documentId, "doc"); return content; },
        onRemoved: signal(), onUpdated: updates},
      action: {setBadgeText: async () => {}, setBadgeBackgroundColor: async () => {}},
      scripting: {executeScript: async () => [{frameId: 0, result: "two-sum", documentId: "doc"}]}
    }
  });
  load(ctx, "worker.js");
  let answer;
  incoming.fire("start", {id: origin.id, url: href, tab: {}}, () => assert.fail());
  incoming.fire("start-sync", {id: origin.id, url: href, tab: {}}, () => assert.fail());
  await new Promise(setImmediate);
  assert.equal(host.messages.length, 0);
  incoming.fire("start", origin, value => { answer = value; });
  await new Promise(setImmediate);
  assert.equal(answer, undefined);
  host.onMessage.fire({ready: true});
  assert.equal(answer.running, true);
  for (const event of ["EDITOR_FOCUS", "ACTIVE", "EDITOR_FOCUS", "EDITOR_BLUR", "EDIT", "BLUR", "EDITOR_FOCUS"]) {
    content.onMessage.fire(event);
  }
  assert.deepEqual(JSON.parse(JSON.stringify(host.messages)),
    ["START", "ACTIVE", "EDITOR_FOCUS", "EDITOR_BLUR", "EDIT", "BLUR"].map(event => ({problem: "two-sum", event})));
  updates.fire(8, {url: "https://example.org"});
  assert.equal(content.closed, undefined);
  updates.fire(7, {url: href.replace("description", "solutions")});
  assert.ok(host.closed && content.closed);
  content.onMessage.fire("SUBMIT");
  assert.equal(host.messages.length, 6);
}

function editor() {
  const doc = {hidden: false, hasFocus: () => true, querySelector: () => null, querySelectorAll: () => []};
  let reads = 0, text = "first\r\n练习🧩\r\nnot rendered";
  const node = {isConnected: true, ownerDocument: doc, closest: () => null, matches: s => s === ".monaco-editor",
    getClientRects: () => [1]};
  const model = {getValue: () => { reads++; return text; }, getValueLength: () => text.length};
  const main = {getDomNode: () => node, getModel: () => model, hasTextFocus: () => true, getOption: () => false};
  const api = {getEditors: () => [main], EditorOption: {readOnly: 9}};
  const window = {monaco: {editor: api}};
  window.top = window;
  const ctx = vm.createContext({document: doc, window, location: {href},
    getComputedStyle: () => ({visibility: "visible", display: "block"})});
  load(ctx, "reader.js");
  const read = () => ctx.readPracticeEditor(href, 12000);
  assert.equal(read().code, "first\n练习🧩\nnot rendered");
  text = "x".repeat(12001);
  assert.equal(read().event, "TOO_LONG");
  doc.hidden = true;
  assert.equal(read(), null);
  doc.hidden = false;
  ctx.location.href = href + "?envType=contest";
  assert.equal(read(), null);
  ctx.location.href = href;
  api.getEditors = () => [main, main];
  assert.equal(read().event, "UNAVAILABLE");
  const other = {...main, getOption: () => true, getModel: () => { throw Error("read-only editor"); }};
  api.getEditors = () => [other, main];
  text = "only editable document";
  assert.equal(read().code, text);
  api.getEditors = () => [main];
  main.getOption = () => true;
  assert.equal(read().event, "UNAVAILABLE");
  main.getOption = () => undefined;
  assert.equal(read().event, "UNAVAILABLE");
  main.getOption = () => false;
  delete api.EditorOption;
  assert.equal(read().event, "UNAVAILABLE");
  assert.equal(reads, 2);
  delete window.monaco;
  doc.querySelector = () => node;
  doc.querySelectorAll = () => [{...node, matches: () => false, value: "editor text"}];
  assert.equal(read().event, "UNAVAILABLE");
  doc.querySelector = () => null;
  assert.equal(read().code, "editor text");
  doc.querySelectorAll = () => [{...node, matches: () => false, closest: () => node,
    get value() { throw Error("Monaco textarea must never be used"); }}];
  assert.equal(read().event, "UNAVAILABLE");
  const cm = {getOption: () => undefined, getValue: () => { reads++; return "plain"; }, hasFocus: () => true};
  doc.querySelectorAll = () => [{...node, matches: sel => sel === ".CodeMirror", CodeMirror: cm}];
  assert.equal(read().event, "UNAVAILABLE");
  assert.equal(reads, 2);
  cm.getOption = () => false;
  assert.equal(read().code, "plain");
}

async function syncWorker() {
  const host = channel(), content = channel(), incoming = signal(), updates = signal();
  let resolve, reads = 0;
  const ctx = vm.createContext({
    importScripts: file => load(ctx, file), URL, setTimeout, clearTimeout,
    chrome: {
      runtime: {id: origin.id, onMessage: incoming, getURL: () => endpoint, connectNative: () => host},
      tabs: {query: async () => [{id: 7, active: true, url: href}],
        connect: () => content, onRemoved: signal(), onUpdated: updates},
      action: {setBadgeText: async () => {}, setBadgeBackgroundColor: async () => {}},
      scripting: {executeScript: async options => {
        if (options.files) return [{frameId: 0, result: "two-sum", documentId: "doc"}];
        assert.equal(options.world, "MAIN");
        assert.equal(options.target.documentIds[0], "doc");
        assert.equal(options.args[0], href);
        reads++;
        return new Promise(r => { resolve = result => r([{frameId: 0, result, documentId: "doc"}]); });
      }}
    }
  });
  load(ctx, "worker.js");
  let answer;
  incoming.fire("start-sync", origin, value => { answer = value; });
  await new Promise(setImmediate);
  host.onMessage.fire({ready: true});
  assert.equal(answer.sync, true);
  assert.equal(host.messages[0].event, "START_SYNC");
  const send = msg => content.onMessage.fire(msg);
  send({read: href});
  send("ACTIVE");
  send({read: href.replace("two-sum", "other")});
  send({read: href + "?envType=contest"});
  assert.equal(reads, 0);
  const read = async (code, interrupt) => {
    const waiting = send({read: href});
    if (interrupt) interrupt();
    resolve({event: "SOURCE", code, focused: true, extra: "never"});
    await waiting;
  };
  await read("stale", () => send("EDIT"));
  await read("old", () => send("BLUR"));
  send({read: href});
  assert.equal(reads, 2);
  send("ACTIVE");
  await read("first");
  await read("first");
  await read("second");
  assert.deepEqual(host.messages.slice(-3).map(m => m.event), ["SOURCE", "EDIT", "SOURCE"]);
  assert.deepEqual(host.messages.filter(m => m.code).map(m => m.code), ["first", "second"]);
  assert.ok(host.messages.every(m => !("extra" in m)));
  incoming.fire("status", origin, value => {answer = value;});
  await new Promise(setImmediate);
  assert.equal(answer.source, "SOURCE");
  assert.ok(!JSON.stringify(answer).includes("second"));
  await read("x".repeat(12001));
  assert.equal(host.messages.at(-1).event, "UNAVAILABLE");
  await read("private", () => updates.fire(7, {url: href.replace("description", "solutions")}));
  assert.ok(host.closed && content.closed);
  assert.ok(!JSON.stringify(host.messages).includes("private"));
}

observer();
editor();
worker().then(syncWorker).catch(error => { console.error(error); process.exitCode = 1; });
