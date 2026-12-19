// Chrome serializes this function into the selected document's MAIN world.
// Use only public editor APIs. Return through executeScript, never a page event.
function readPracticeEditor(expectedUrl, limit) {
  function here() {
    return window === window.top && location.href === expectedUrl && !document.hidden && document.hasFocus();
  }

  function visible(node) {
    if (!node?.isConnected || node.ownerDocument !== document ||
        node.closest("[hidden],[aria-hidden=true],.monaco-diff-editor,[role=dialog]")) return false;
    const style = getComputedStyle(node);
    return style.visibility === "visible" && style.display !== "none" && node.getClientRects().length > 0;
  }

  function complete(code, focused) {
    if (!here()) return null;
    if (typeof code !== "string" || code.includes("\0")) return {event: "UNAVAILABLE"};
    if (code.length > limit) return {event: "TOO_LONG"};
    return {event: "SOURCE", code: code.replace(/\r\n?/g, "\n"), focused: !!focused};
  }

  if (!here()) return null;
  const unavailable = {event: "UNAVAILABLE"};
  try {
    const api = window.monaco?.editor;
    if (typeof api?.getEditors === "function") {
      const readOnly = api.EditorOption?.readOnly;
      if (readOnly == null) return unavailable;
      const editors = api.getEditors().filter(editor => {
        const root = editor.getDomNode();
        return visible(root) && root.matches(".monaco-editor") &&
          editor.getOption(readOnly) === false;
      });
      if (editors.length !== 1) return unavailable;
      const editor = editors[0];
      const model = editor.getModel();
      if (!model || model.isDisposed?.() || model.isAttachedToEditor?.() === false) return unavailable;
      if (model.getValueLength?.() > limit) return {event: "TOO_LONG"};
      const code = model.getValue();
      if (editor.getModel() !== model) return unavailable;
      return complete(code, editor.hasTextFocus());
    }
    // Public CodeMirror 5 instance or a dedicated, stand-alone plain text editor.
    // Monaco's textarea and rendered lines are partial, even on short examples.
    if (document.querySelector(".monaco-editor")) return unavailable;
    const roots = Array.from(document.querySelectorAll(
      "[data-e2e-locator='code-editor'] .CodeMirror,textarea[data-e2e-locator='code-editor']"
    )).filter(node => visible(node) && !node.closest(".monaco-editor,.cm-editor") &&
      (node.matches(".CodeMirror") || !node.closest(".CodeMirror") && !node.readOnly && !node.disabled));
    if (roots.length !== 1) return unavailable;
    const root = roots[0];
    if (root.matches(".CodeMirror")) {
      const cm = root.CodeMirror;
      if (!cm || cm.getOption("readOnly") !== false) return unavailable;
      return complete(cm.getValue(), cm.hasFocus());
    }
    return complete(root.value, root === document.activeElement);
  } catch {
    return unavailable;
  }
}
