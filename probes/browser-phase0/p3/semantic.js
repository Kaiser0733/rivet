() => {
  const salt = () => Array.from(crypto.getRandomValues(new Uint32Array(3)), n =>
    n.toString(16).padStart(8, "0")).join("");
  const clean = s => s.replace(/\s+/g, " ").trim();
  const visible = el => !el.closest("[inert],[hidden],[aria-hidden=true]") &&
    el.checkVisibility({visibilityProperty: true, opacityProperty: true}) &&
    el.getClientRects().length > 0;
  let token, refs = new Map(), dirty;
  const observer = new MutationObserver(() => { dirty = true; });
  observer.observe(document.body, {subtree:true, childList:true, characterData:true, attributes:true});
  const changed = () => { dirty = true; };
  document.addEventListener("input", changed, true);
  document.addEventListener("change", changed, true);
  addEventListener("hashchange", changed, true);

  function snapshot() {
    observer.takeRecords();
    dirty = false;
    token = salt();
    refs = new Map();
    const items = [];
    for (const el of document.querySelectorAll("h1,h2,table,input,button,a[href],[role=status]")) {
      if (!visible(el)) continue;
      if (el.matches("h1,h2,[role=status]")) {
        items.push({role:el.matches("[role=status]") ? "status" : "heading", text:clean(el.innerText)});
      } else if (el.matches("table")) {
        const cells = tr => Array.from(tr.cells).filter(visible).map(cell => clean(cell.innerText));
        const headers = el.tHead ? Array.from(el.tHead.rows).filter(visible).map(cells) : [];
        const rows = Array.from(el.tBodies).flatMap(body => Array.from(body.rows).filter(visible).map(cells));
        items.push({role:"table", name:el.caption ? clean(el.caption.innerText) : "", headers, rows});
      } else {
        if (el.matches(":disabled,[aria-disabled=true]")) continue;
        if (el.matches("input") && el.type !== "text") continue;
        const role = el.matches("input") ? "textbox" : el.matches("a") ? "link" : "button";
        const name = el.getAttribute("aria-label") || (role === "textbox"
          ? Array.from(el.labels || [], label => label.innerText).join(" ") : el.innerText);
        const ref = salt();
        refs.set(ref, {el,role});
        const item = {role, name:clean(name), ref};
        if (role === "textbox") item.value = el.value;
        items.push(item);
      }
    }
    return {token, items};
  }

  function act(action) {
    const target = refs.get(action.ref);
    if (dirty || observer.takeRecords().length || action.token !== token || (target && !target.el.isConnected)) {
      return {status:"stale", snapshot:snapshot()};
    }
    if (!target) return {status:"invalid"};
    const {el,role} = target;
    if (!visible(el) || el.matches(":disabled,[aria-disabled=true]")) {
      return {status:"stale", snapshot:snapshot()};
    }
    if (action.op === "click" && (role === "link" || role === "button")) {
      el.click();
    } else if (action.op === "fill" && role === "textbox" && typeof action.text === "string") {
      el.value = action.text;
      el.dispatchEvent(new Event("input", {bubbles:true}));
      el.dispatchEvent(new Event("change", {bubbles:true}));
    } else {
      return {status:"invalid"};
    }
    refs.clear();
    dirty = true;
    return {status:"applied"};
  }
  return {snapshot, act};
}
