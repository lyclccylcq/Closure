const state = document.querySelector("#state");
const button = document.querySelector("#action");

async function request(command) {
  button.disabled = true;
  try {
    const result = await chrome.runtime.sendMessage(command);
    if (result.error) {
      state.textContent = result.error;
    } else if (result.running) {
      state.textContent = "正在陪练 · " + result.slug;
    } else {
      state.textContent = result.allowed === false ? "请打开力扣中国站的普通练习题描述页。" :
        command === "stop" ? "已停止，本题材料已清空。" : "先在桌宠右键菜单打开「力扣陪练」，点击「连接浏览器」。";
    }
    button.textContent = result.running ? "停止本题" : "开启本题陪练";
    button.onclick = () => request(result.running ? "stop" : "start");
    button.disabled = !result.running && result.allowed === false;
  } catch {
    state.textContent = "页面已变化，请重新打开扩展。";
  }
}
request("status");
