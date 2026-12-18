// No dependencies or network. Replay editor activity without exposing text to the extension.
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
    URL, AbortController, window, performance, location: {href},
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
  const input = {isTrusted: true, target: {closest: () => true},
    get data() { throw new Error("editor content accessed"); }};
  handlers.input({isTrusted: false});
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
  await new Promise(setImmediate);
  assert.equal(host.messages.length, 0);
  incoming.fire("start", origin, value => { answer = value; });
  await new Promise(setImmediate);
  assert.equal(answer, undefined);
  host.onMessage.fire({ready: true});
  assert.equal(answer.running, true);
  content.onMessage.fire("EDIT");
  assert.deepEqual(JSON.parse(JSON.stringify(host.messages)), [
    {problem: "two-sum", event: "START"}, {problem: "two-sum", event: "EDIT"}
  ]);
  updates.fire(8, {url: "https://example.org"});
  assert.equal(content.closed, undefined);
  updates.fire(7, {url: href.replace("description", "solutions")});
  assert.ok(host.closed && content.closed);
  content.onMessage.fire("SUBMIT");
  assert.equal(host.messages.length, 2);
}
observer();
worker().catch(error => { console.error(error); process.exitCode = 1; });
