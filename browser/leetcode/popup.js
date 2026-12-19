const state = document.querySelector("#state");
const button = document.querySelector("#action");
const sync = document.querySelector("#sync");
const notice = document.querySelector("#notice");
const explanation = notice.textContent;

async function request(command) {
  sync.disabled = button.disabled = true;
  try {
    const result = await chrome.runtime.sendMessage(command);
    sync.hidden = !!result.running;
    if (result.running) {
      state.textContent = (result.sync ? "已连接 · 本机代码同步" : "已连接 · 只看状态") + " · " + result.slug;
      notice.textContent = !result.sync ? "不读取代码。要切换模式，请停止后重新开启本题。" :
        result.source === "TOO_LONG" ? "超过 12000 个字符，没有同步。请精简代码，或在桌宠里只找思路。" :
        result.source === "UNAVAILABLE" ? "暂时读不到完整代码。请回到题目描述页，点一下编辑器。" :
        result.source === "SOURCE" ? "代码已到本机。打开桌宠的「力扣陪练」即可检查预览，确认后才会发送。" :
        "关闭弹窗，回到编辑器继续写题。在桌宠中预览并确认后，才会发给模型。";
    } else {
      notice.textContent = explanation;
      state.textContent = result.error || (result.allowed === false ? "请打开力扣中国站的普通练习题描述页。" :
        command === "stop" ? "已停止，本题材料已清空。" : "先在桌宠右键菜单打开「力扣陪练」，点击「连接浏览器」。");
    }
    button.textContent = result.running ? "停止本题" : "只看练习状态，不读代码";
    button.onclick = () => request(result.running ? "stop" : "start");
    sync.onclick = () => request("start-sync");
    sync.disabled = button.disabled = result.allowed === false;
  } catch {
    state.textContent = "页面已变化，请重新打开扩展。";
  }
}
request("status");
