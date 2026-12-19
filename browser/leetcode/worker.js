importScripts("rules.js");
importScripts("reader.js");

let current = null;
const {problem, valid} = practiceRules;
const absent = "未连到可露。请在桌宠里点「连接浏览器」，并确认已更新本机转发程序。";
const limit = 12000;

function finish(session, error) {
  if (current !== session) return;
  current = null;
  session.last = null;
  clearTimeout(session.timer);
  session.channel?.disconnect();
  session.host?.disconnect();
  session.done?.({error: error || "本题已停止。"});
  chrome.action.setBadgeText({tabId: session.id, text: ""}).catch(() => {});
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

// A request is bound to the original top-level document, URL and editing epoch.
// A late result cannot revive code after an edit, backgrounding or navigation.
async function sample(session, href) {
  if (current !== session || !session.sync || session.done || !session.active || session.reading ||
      typeof href !== "string" || href.length > 1024 || problem(href) !== session.slug) return;
  session.reading = true;
  const epoch = session.epoch;
  let result;
  try {
    const [frame] = await chrome.scripting.executeScript({
      target: {tabId: session.id, documentIds: [session.documentId]},
      world: "MAIN", func: readPracticeEditor, args: [href, limit]
    });
    if (frame?.frameId !== 0 || frame.documentId !== session.documentId) return finish(session);
    result = frame.result;
  } catch {
    result = {event: "UNAVAILABLE"};
  } finally {
    session.reading = false;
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
  if (current !== session) return;
  if (session.sync && event && typeof event === "object" && typeof event.read === "string") {
    return sample(session, event.read);
  }
  if (!valid(event) || event === "END") return finish(session);
  if (["ACTIVE", "BLUR", "HIDDEN"].includes(event)) {
    session.active = event === "ACTIVE";
    invalidate(session, event === "HIDDEN");
  }
  if ((event === "EDITOR_FOCUS" || event === "EDITOR_BLUR") && !session.active) return;
  if (event === "EDIT") invalidate(session, true);
  if (event === "ACCEPTED") {
    invalidate(session, true);
    session.active = false;
  }
  post(session, event);
}

function status(session) {
  return {running: true, slug: session.slug, sync: session.sync, source: session.last?.event};
}

async function begin(tab, sync, done) {
  const slug = problem(tab.url);
  if (!tab.active || tab.incognito || !slug) return done({error: "仅支持力扣中国站普通练习题的描述页。"});
  if (current) return done({error: "请先停止上一题。"});
  const session = current = {id: tab.id, slug, sync, done, epoch: 0, active: false};
  session.timer = setTimeout(() => finish(session, absent), 5000);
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
      finish(session, absent);
    });
    channel.onDisconnect.addListener(() => {
      void chrome.runtime.lastError;
      finish(session);
    });
    host.onMessage.addListener(message => {
      if (current !== session || message?.ready !== true || !session.done) return;
      clearTimeout(session.timer);
      chrome.action.setBadgeBackgroundColor({tabId: tab.id, color: "#16666d"});
      chrome.action.setBadgeText({tabId: tab.id, text: sync ? "码" : "练"});
      session.done(status(session));
      session.done = null;
      channel.postMessage(sync ? {slug, sync: true} : slug);
    });
    channel.onMessage.addListener(event => receive(session, event));
    post(session, sync ? "START_SYNC" : "START");
  } catch { finish(session, absent); }
}

// The popup is the only authority that can open a native connection.
chrome.runtime.onMessage.addListener((message, sender, reply) => {
  if (sender.id !== chrome.runtime.id || sender.url !== chrome.runtime.getURL("popup.html") || sender.tab) return;
  if (message === "stop") {
    if (current) finish(current);
    reply({running: false});
  } else if (["start", "start-sync", "status"].includes(message)) {
    chrome.tabs.query({active: true, lastFocusedWindow: true}).then(([tab]) => {
      if (!tab) return reply({error: "请回到练习页。"});
      if (message !== "status") return begin(tab, message === "start-sync", reply);
      reply(current ? status(current) : {running: false, allowed: !!problem(tab.url) && !tab.incognito});
    }).catch(() => reply({error: "请重新打开扩展。"}));
    return true;
  }
});

chrome.tabs.onRemoved.addListener(id => {
  if (current?.id === id) finish(current);
});
chrome.tabs.onUpdated.addListener((id, change) => {
  const session = current;
  if (session?.id !== id || !change.url) return;
  if (problem(change.url, true) !== session.slug) return finish(session);
  invalidate(session, false);
});
