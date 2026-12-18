importScripts("rules.js");

let current = null;
const {problem, valid} = practiceRules;
const absent = "未连到可露。请确认已安装本机转发程序，并在桌宠里点击「连接浏览器」。";

function finish(session, error) {
  if (current !== session) return;
  current = null;
  clearTimeout(session.timer);
  session.channel?.disconnect();
  session.host?.disconnect();
  session.done?.({error: error || "本题已停止。"});
  chrome.action.setBadgeText({tabId: session.id, text: ""}).catch(() => {});
}

async function begin(tab, done) {
  const slug = problem(tab.url);
  if (!tab.active || tab.incognito || !slug) return done({error: "仅支持力扣中国站普通练习题的描述页。"});
  if (current) return done({error: "请先停止上一题。"});
  const session = current = {id: tab.id, slug, done};
  session.timer = setTimeout(() => finish(session, absent), 5000);
  try {
    const [frame] = await chrome.scripting.executeScript({
      target: {tabId: tab.id, frameIds: [0]}, files: ["rules.js", "observe.js"]
    });
    if (current !== session) return;
    if (!frame?.documentId || frame.frameId !== 0 || frame.result !== slug) {
      return finish(session, "页面发生变化，请回到普通练习题重新开启。");
    }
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
      chrome.action.setBadgeText({tabId: tab.id, text: "练"});
      session.done({running: true, slug});
      session.done = null;
    });
    channel.onMessage.addListener(event => {
      if (current !== session) return;
      if (!valid(event) || event === "END") return finish(session);
      host.postMessage({problem: slug, event});
    });
    host.postMessage({problem: slug, event: "START"});
    channel.postMessage(slug);
  } catch { finish(session, absent); }
}

// The popup is the only authority that can open a native connection.
chrome.runtime.onMessage.addListener((message, sender, reply) => {
  if (sender.id !== chrome.runtime.id || sender.url !== chrome.runtime.getURL("popup.html") || sender.tab) return;
  if (message === "stop") {
    if (current) finish(current);
    reply({running: false});
  } else if (message === "start" || message === "status") {
    chrome.tabs.query({active: true, lastFocusedWindow: true}).then(([tab]) => {
      if (!tab) return reply({error: "请回到练习页。"});
      if (message === "start") return begin(tab, reply);
      reply({running: !!current, slug: current?.slug, allowed: !!problem(tab.url) && !tab.incognito});
    }).catch(() => reply({error: "请重新打开扩展。"}));
    return true;
  }
});

chrome.tabs.onRemoved.addListener(id => {
  if (current?.id === id) finish(current);
});
chrome.tabs.onUpdated.addListener((id, change) => {
  if (current?.id === id && change.url && problem(change.url, true) !== current.slug) finish(current);
});
