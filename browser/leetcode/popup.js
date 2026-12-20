const state = document.querySelector("#state");
const button = document.querySelector("#action");
const sync = document.querySelector("#sync");
const notice = document.querySelector("#notice");
const explanation = notice.textContent;

let refresh, revision = 0;
async function request(command, background = false) {
  const attempt = ++revision;
  clearTimeout(refresh);
  if (!background) sync.disabled = button.disabled = true;
  if (command === "start" || command === "start-sync") state.textContent = "正在等待桌宠和题页确认…";
  try {
    const result = await chrome.runtime.sendMessage(command);
    if (attempt !== revision) return;
    const session = result.pending || result.running;
    sync.hidden = !!session;
    if (result.pending || result.paused) {
      state.textContent = result.pending ? "正在等待桌宠和题页确认…" : "陪练暂停 · 等待原题页响应";
      notice.textContent = result.pending ? "连接成功后，点回编辑器即可。" :
        "已暂停计时并清空本题材料。请点回原题页，恢复响应后自动继续。连续 30 秒无响应会结束本题。";
    } else if (result.running) {
      state.textContent = (result.sync ? "已连接 · 本机代码同步" : "已连接 · 只看状态") + " · " + result.slug;
      notice.textContent = !result.sync ? "不读取代码。回到题页后，纯读题 2 分钟、光标进入 1 分钟或停笔 20 秒时可露会询问。" :
        result.source === "TOO_LONG" ? "超过 12000 个字符，没有同步。请精简代码，或在桌宠里只找思路。" :
        result.source === "UNAVAILABLE" ? "暂时读不到完整代码。请回到题目描述页，点一下编辑器。" :
        result.source === "SOURCE" ? "代码已到本机。单击可露即可求助，卡片会标明是否发送代码。可先查看并删改。" :
        "关闭弹窗，回到编辑器继续写题。单击可露可直接求助。卡片上确认后才发给模型。";
    } else {
      notice.textContent = explanation;
      state.textContent = result.error || (result.allowed === false ? "请打开力扣中国站的普通练习题描述页。" :
        command === "stop" ? "已停止，本题材料已清空。" : "先在桌宠右键菜单打开「力扣陪练」，点击「连接浏览器」。");
    }
    button.textContent = session ? "停止本题" : "只看练习状态，不读代码";
    button.onclick = () => request(session ? "stop" : "start");
    sync.onclick = () => request("start-sync");
    sync.disabled = button.disabled = result.allowed === false;
    if (session) refresh = setTimeout(() => request("status", true), 1000);
  } catch {
    if (attempt !== revision) return;
    sync.disabled = button.disabled = true;
    state.textContent = "页面已变化，请重新打开扩展。";
  }
}
request("status");
