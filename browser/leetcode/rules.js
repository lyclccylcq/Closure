// Shared by the isolated content script and the service worker. No persistent host access.
globalThis.practiceRules = (() => {
  const events = new Set(["ACTIVE", "BLUR", "HIDDEN", "EDITOR_FOCUS", "EDITOR_BLUR", "EDIT", "RUN", "SUBMIT", "SAMPLE_OK",
    "ACCEPTED", "WRONG", "COMPILE", "RUNTIME", "LIMIT", "UNKNOWN", "TICK", "END"]);

  function problem(href, submission = false) {
    try {
      const url = new URL(href);
      if (url.origin !== "https://leetcode.cn" || url.username || url.password || url.hash) return null;
      for (const [key, value] of url.searchParams) {
        if (!["envType", "envId", "favorite", "listId"].includes(key) ||
            !/^[a-z0-9_-]{1,100}$/i.test(value) || /contest|exam|interview|assessment|mock/i.test(value)) return null;
      }
      const match = url.pathname.match(/^\/problems\/([a-z0-9][a-z0-9-]{0,159})(?:\/(description|submissions\/[0-9]+))?\/?$/);
      if (!match || (match[2]?.startsWith("submissions/") && !submission)) return null;
      return match[1];
    } catch { return null; }
  }

  function valid(event) {
    return typeof event === "string" && events.has(event);
  }

  // Only exact, short verdict labels, never the contents of the editor or test case.
  const labels = new Map([
    ["WRONG", ["解答错误", "答案错误", "Wrong Answer"]],
    ["COMPILE", ["编译出错", "编译错误", "Compile Error", "Compilation Error"]],
    ["RUNTIME", ["执行出错", "运行出错", "运行错误", "Runtime Error"]],
    ["LIMIT", ["超出时间限制", "超出内存限制", "Time Limit Exceeded", "Memory Limit Exceeded"]],
    ["OK", ["通过", "解答通过", "Accepted"]],
    ["WAIT", ["判题中", "执行中", "正在执行", "等待中", "Pending", "Judging", "Running"]]
  ].flatMap(([kind, names]) => names.map(name => [name, kind])));

  function verdict(value) {
    return typeof value === "string" && value.length <= 48
      ? labels.get(value.trim().replace(/[.…。]+$/, "")) : undefined;
  }

  return Object.freeze({problem, valid, verdict});
})();
