// Programmatically injected in Chrome's isolated world, in the top frame only.
(() => {
  const {problem, verdict} = practiceRules;
  const slug = problem(location.href);
  if (!slug || window !== window.top) return null;

  // Reinjection after disconnect must not accumulate listeners on a long-lived SPA.
  globalThis.stopPractice?.();
  let port, observer, timer, request, focus = "", edited = false, submitted = false;
  let sync = false, editorFocus = false, caret = false, settle;
  const abort = new AbortController();
  const options = {capture: true, signal: abort.signal};
  const editor = ".monaco-editor,.cm-editor,.CodeMirror,[data-e2e-locator='code-editor']";
  const writing = ".monaco-editor,[data-e2e-locator='code-editor']";
  const excluded = ".find-widget,.suggest-widget,[role=search],.monaco-diff-editor,[role=dialog]," +
    ".readonly,[readonly],[aria-readonly=true],[disabled],[aria-disabled=true],[hidden]";
  const panel = "[data-e2e-locator*='result'],[data-cy*='result'],[role='tabpanel'],[aria-live],[data-e2e-locator*='submission']";
  const unrelated = editor + ",pre,code,textarea,[contenteditable],[hidden],[aria-hidden=true]";

  function stop() {
    abort.abort();
    clearInterval(timer);
    clearTimeout(settle);
    observer?.disconnect();
    chrome.runtime.onConnect.removeListener(connect);
    const channel = port;
    port = null;
    channel?.disconnect();
    delete globalThis.stopPractice;
  }
  globalThis.stopPractice = stop;

  function send(event) {
    if (!port) return;
    if (problem(location.href, submitted) !== slug) return stop();
    try { port.postMessage(event); }
    catch { stop(); }
  }

  // Focus edges only. Even with code sync off, Monaco may use a native EditContext
  // instead of a textarea. Neither cursor blinking nor a heartbeat is an edit.
  function atEditor() {
    let node = document.activeElement;
    while (node?.shadowRoot?.activeElement) node = node.shadowRoot.activeElement;
    return !!node?.closest?.(writing) && !node.closest(excluded) &&
      node.matches("textarea,.native-edit-context,[role=textbox],[contenteditable=true],[contenteditable=plaintext-only]");
  }

  function visibility() {
    const state = document.hidden ? "HIDDEN" : document.hasFocus() ? "ACTIVE" : "BLUR";
    if (state !== focus) {
      focus = state;
      if (state !== "ACTIVE") {
        request = null;
        caret = false;
        edited = false;
        clearTimeout(settle);
      }
      send(state);
    }
    if (state !== "ACTIVE") return false;
    if (!editorFocus) return true;
    const next = atEditor();
    if (next !== caret) {
      caret = next;
      send(caret ? "EDITOR_FOCUS" : "EDITOR_BLUR");
    }
    return true;
  }

  function sample() {
    if (sync && visibility() && problem(location.href) === slug) send({read: location.href});
  }

  function edit(event) {
    // Inspect only the editable container. Do not access event.data, keys, clipboard or the model.
    if (!event.isTrusted || !event.target.closest?.(writing) ||
        event.target.closest(excluded) ||
        !visibility()) return;
    if (sync && !edited) send("EDIT");
    edited = true;
    request = null;
    if (sync) {
      clearTimeout(settle);
      settle = setTimeout(() => { flush(); sample(); }, 120);
    }
  }

  function flush() {
    if (edited) {
      edited = false;
      if (!sync) send("EDIT");
    }
  }

  function click(event) {
    if (!event.isTrusted || !visibility()) return;
    const button = event.target.closest?.("button,[role=button]");
    if (!button || button.closest(unrelated) || button.disabled || button.getAttribute("aria-disabled") === "true") return;
    const locator = button.getAttribute("data-e2e-locator");
    const name = button.getAttribute("aria-label") || button.getAttribute("title") ||
      (button.childElementCount < 5 ? button.textContent.trim() : "");
    const run = locator === "console-run-button" || /^(运行|执行代码|Run|Run Code)$/.test(name);
    const submit = locator === "console-submit-button" || /^(提交|提交解答|Submit)$/.test(name);
    if (run === submit) return;
    flush();
    observer.takeRecords();
    const kind = submit ? "SUBMIT" : "RUN";
    submitted = submit;
    request = {kind, button, started: performance.now(), busy: false};
    send(kind);
  }

  function inspect(node) {
    if (!request || node.nodeType !== Node.TEXT_NODE) return;
    const parent = node.parentElement;
    if (!parent || parent.closest(unrelated) || !parent.closest(panel)) return;
    const label = verdict(node.nodeValue);
    if (!label || !parent.getClientRects().length) return;
    if (label === "WAIT") {
      request.busy = true;
      return;
    }
    // A rerender of a previous verdict, without a fresh pending phase, is not a new failure.
    if (!request.busy) return;
    const result = label === "OK" ? (request.kind === "SUBMIT" ? "ACCEPTED" : "SAMPLE_OK") : label;
    request = null;
    send(result);
  }

  function changes(records) {
    if (!request || !visibility()) return;
    let budget = 500;
    for (const record of records) {
      if (!request) return;
      if (record.type === "attributes") {
        if (record.target === request.button && (record.target.disabled ||
            record.target.getAttribute("aria-busy") === "true")) request.busy = true;
        continue;
      }
      if (record.type === "characterData") inspect(record.target);
      for (const root of record.addedNodes) {
        if (!request || --budget < 0) return;
        if (root.nodeType === Node.TEXT_NODE) inspect(root);
        else if (root.nodeType === Node.ELEMENT_NODE && !root.closest(unrelated)) {
          const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT);
          while (request && budget-- > 0 && walker.nextNode()) inspect(walker.currentNode);
        }
      }
    }
  }

  function connect(channel) {
    if (port || channel.name !== "practice" || channel.sender?.id !== chrome.runtime.id) return;
    port = channel;
    port.onDisconnect.addListener(stop);
    port.onMessage.addListener(expected => {
      if (timer && Number.isSafeInteger(expected?.probe)) {
        // Only this document's original port can answer. Recheck the URL in
        // send(), discard pending observations and report current focus first.
        clearTimeout(settle);
        edited = caret = false;
        request = null;
        focus = document.hidden ? "HIDDEN" : document.hasFocus() ? "ACTIVE" : "BLUR";
        send({probe: expected.probe, state: focus});
        visibility();
        sample();
        return;
      }
      // Unpacked updates can pair this file with an older, still-running worker.
      // Legacy workers send a slug or {slug, sync: true} and reject unknown events.
      const target = typeof expected === "string" ? expected : expected?.slug;
      if (timer || target !== slug || problem(location.href) !== slug) return stop();
      sync = expected?.sync === true;
      editorFocus = expected?.editorFocus === true;
      observer = new MutationObserver(changes);
      observer.observe(document.documentElement, {childList: true, subtree: true, characterData: true,
        attributeFilter: ["disabled", "aria-busy"]});
      document.addEventListener("input", edit, options);
      document.addEventListener("click", click, options);
      document.addEventListener("visibilitychange", visibility, options);
      document.addEventListener("focusin", visibility, options);
      // During a descendant's blur activeElement may transiently be <body>.
      window.addEventListener("focus", visibility, {signal: abort.signal});
      window.addEventListener("blur", visibility, {signal: abort.signal});
      window.addEventListener("pagehide", stop, options);
      let ticks = 0;
      visibility();
      sample();
      timer = setInterval(() => {
        if (problem(location.href, submitted) !== slug) return stop();
        visibility();
        flush();
        sample();
        if (request && performance.now() - request.started > 60_000) {
          request = null;
          send("UNKNOWN");
        }
        if (++ticks % 4 === 0) send("TICK");
      }, 500);
    });
  }

  chrome.runtime.onConnect.addListener(connect);
  return slug;
})();
