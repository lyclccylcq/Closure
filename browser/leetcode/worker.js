importScripts("rules.js");
importScripts("reader.js");

let current = null;
const {problem, valid} = practiceRules;
const absent = "未连到可露。请在桌宠里点「连接浏览器」，并确认已更新本机转发程序。";
const pageLost = "题页已关闭、刷新或切换。请回到普通练习题重新开启。";
const timedOut = "题页长时间未响应，本题已停止。请在原题页重新开启。";
const limit = 12000;
const focusStates = new Set(["ACTIVE", "BLUR", "HIDDEN"]);
let lastStop = null;

function badge(session, text) {
  chrome.action.setBadgeText({tabId: session.id, text}).catch(() => {});
}

function finish(session, error) {
  if (current !== session) return;
  current = null;
  lastStop = error ? {id: session.id, error} : null;
  session.last = null;
  clearTimeout(session.timer);
  session.channel?.disconnect();
  session.host?.disconnect();
  badge(session, "");
  session.done?.({error: error || "本题已停止。"});
}

function post(session, event, code) {
  const message = {problem: session.slug, event};
  if (event === "SOURCE") message.code = code;
  try { session.host.postMessage(message); }
  catch { finish(session, absent); }
}

function invalidate(session, forget) {
  session.epoch++;
  if (forget) session.last = null;
}

// A frozen renderer cannot send its normal 2 s heartbeat. Withdraw the preview
// and stop the desktop clock before its 8 s timeout. The worker can only keep
// an inactive session alive while the original document confirms its state.
function watch(session) {
  clearTimeout(session.timer);
  session.deadline = Date.now() + 30000;
  session.timer = setTimeout(() => {
    if (current !== session) return;
    session.active = false;
    invalidate(session, true);
    session.reading = null;
    session.probe = session.epoch;
    post(session, "HIDDEN");
    if (current !== session) return;
    badge(session, "停");
    try { session.channel.postMessage({probe: session.probe}); }
    catch { return finish(session, pageLost); }
    function wait() {
      if (current !== session || !session.probe) return;
      const left = session.deadline - Date.now();
      if (left <= 0) return finish(session, timedOut);
      session.timer = setTimeout(() => {
        if (current !== session || !session.probe) return;
        post(session, "TICK");
        wait();
      }, Math.min(2000, left));
    }
    wait();
  }, 4500);
}

// A request is bound to the original top-level document, URL and editing epoch.
// A late result cannot revive code after an edit, backgrounding or navigation.
async function sample(session, href) {
  if (current !== session || !session.sync || session.done || !session.active || session.reading != null ||
      typeof href !== "string" || href.length > 1024 || problem(href) !== session.slug) return;
  const epoch = session.epoch;
  session.reading = epoch;
  let result;
  try {
    const [frame] = await chrome.scripting.executeScript({
      target: {tabId: session.id, documentIds: [session.documentId]},
      world: "MAIN", func: readPracticeEditor, args: [href, limit]
    });
    if (current !== session || epoch !== session.epoch) return;
    // An empty injection result is a missed sample. A different frame is a lost document.
    if (frame && (frame.frameId !== 0 || frame.documentId !== session.documentId)) return finish(session, pageLost);
    result = frame?.result;
  } catch {
    result = {event: "UNAVAILABLE"};
  } finally {
    if (session.reading === epoch) session.reading = null;
  }
  if (current !== session || epoch !== session.epoch || !session.active || result === null) return;
  let event = "UNAVAILABLE", code;
  if (result?.event === "TOO_LONG") event = "TOO_LONG";
  if (result?.event === "SOURCE" && typeof result.code === "string" && result.code.length <= limit &&
      !/[\u0000\uD800-\uDFFF]/u.test(result.code)) {
    event = "SOURCE";
    code = result.code;
  }
  const last = session.last;
  if (last?.event === event && last.code === code) return;
  // Some Monaco configurations use EditContext rather than dispatching input.
  if (last?.event === "SOURCE" && event === "SOURCE" && result.focused === true) post(session, "EDIT");
  if (current !== session) return;
  session.last = {event, code};
  post(session, event, code);
}

function receive(session, event) {
  if (current !== session || !session.ready) return;
  if (event === "END") return finish(session, pageLost);
  if (session.probe) {
    if (Date.now() >= session.deadline) return finish(session, timedOut);
    if (event?.probe !== session.probe || !focusStates.has(event.state)) return;
    session.probe = null;
    event = event.state;
    badge(session, session.sync ? "码" : "练");
  }
  if (session.done && !focusStates.has(event)) return;
  if (typeof event?.read === "string") return sample(session, event.read);
  if (!valid(event)) return finish(session, pageLost);
  if (focusStates.has(event)) {
    session.active = event === "ACTIVE";
    invalidate(session, event === "HIDDEN");
  }
  if ((event === "EDITOR_FOCUS" || event === "EDITOR_BLUR") && !session.active) return;
  if (event === "EDIT") invalidate(session, true);
  if (event === "ACCEPTED") {
    invalidate(session, true);
    session.active = false;
    session.accepted = true;
  }
  post(session, event);
  if (current !== session) return;
  watch(session);
  if (session.done) {
    chrome.action.setBadgeBackgroundColor({tabId: session.id, color: "#16666d"}).catch(() => {});
    badge(session, session.sync ? "码" : "练");
    const reply = session.done;
    session.done = null;
    reply(status(session));
  }
}

function status(session) {
  return {running: !session.done, pending: !!session.done, paused: !!session.probe,
    slug: session.slug, sync: session.sync, source: session.last?.event};
}

async function begin(tab, sync, done) {
  const slug = problem(tab.url);
  if (!tab.active || tab.incognito || !slug) return done({error: "仅支持力扣中国站普通练习题的描述页。"});
  if (current) return done({error: "请先停止上一题。"});
  const session = current = {id: tab.id, slug, sync, done, epoch: 0, active: false};
  lastStop = null;
  session.timer = setTimeout(() => finish(session, session.ready ? timedOut : absent), 5000);
  try {
    const [frame] = await chrome.scripting.executeScript({
      target: {tabId: tab.id, frameIds: [0]}, files: ["rules.js", "observe.js"]
    });
    if (current !== session) return;
    if (!frame?.documentId || frame.frameId !== 0 || frame.result !== slug) {
      return finish(session, "页面发生变化，请回到普通练习题重新开启。");
    }
    session.documentId = frame.documentId;
    const channel = session.channel = chrome.tabs.connect(tab.id, {
      name: "practice", documentId: frame.documentId
    });
    const host = session.host = chrome.runtime.connectNative("app.closure.practice");
    host.onDisconnect.addListener(() => {
      void chrome.runtime.lastError;
      finish(session, session.accepted ? "提交通过，本题已结束。" :
        session.done ? absent : "桌宠连接已断开。请确认陪练面板已开启连接，再重新开启本题。");
    });
    channel.onDisconnect.addListener(() => {
      void chrome.runtime.lastError;
      finish(session, pageLost);
    });
    host.onMessage.addListener(message => {
      if (current !== session || message?.ready !== true || session.ready) return;
      session.ready = true;
      try { channel.postMessage({slug, sync, editorFocus: true}); }
      catch { finish(session, pageLost); }
    });
    channel.onMessage.addListener(event => receive(session, event));
    post(session, sync ? "START_SYNC" : "START");
  } catch { finish(session, absent); }
}

// The popup is the only authority that can open a native connection.
chrome.runtime.onMessage.addListener((message, sender, respond) => {
  if (sender.id !== chrome.runtime.id || sender.url !== chrome.runtime.getURL("popup.html") || sender.tab) return;
  const reply = result => respond({...result, editorFocus: true});
  if (message === "stop") {
    if (current) finish(current);
    reply({running: false});
  } else if (["start", "start-sync", "status"].includes(message)) {
    chrome.tabs.query({active: true, lastFocusedWindow: true}).then(([tab]) => {
      if (!tab) return reply({error: "请回到练习页。"});
      if (message !== "status") return begin(tab, message === "start-sync", reply);
      reply(current ? status(current) : {running: false, allowed: !!problem(tab.url) && !tab.incognito,
        error: lastStop?.id === tab.id ? lastStop.error : undefined});
    }).catch(() => reply({error: "请重新打开扩展。"}));
    return true;
  }
});

chrome.tabs.onRemoved.addListener(id => {
  if (current?.id === id) finish(current);
  if (lastStop?.id === id) lastStop = null;
});
chrome.tabs.onUpdated.addListener((id, change) => {
  const session = current;
  if (session?.id !== id || !change.url) return;
  if (problem(change.url, true) !== session.slug) return finish(session, pageLost);
  invalidate(session, false);
});
