// This is the quick fixture operator, not an agent tool or a general login helper.
(() => {
  "use strict";
  const match = /^\/p6\/([0-9a-f]{16})\/login$/.exec(location.pathname);
  const origin = "http://127.0.0.1:8765";
  if (window !== top || !match || location.href !== origin + location.pathname) return;
  const initial = location.href;
  let closed = false;
  let used = false;
  addEventListener("pagehide", () => { closed = true; }, {once:true});

  const tags = el => [...el.children].map(x => x.tagName).join(" ");
  const plain = el => [...el.childNodes].every(x => x.nodeType === Node.TEXT_NODE);
  const visible = el => el.checkVisibility({visibilityProperty:true, opacityProperty:true})
    && el.getClientRects().length > 0 && !el.closest("[hidden],[inert],[aria-hidden=true]");
  const attrs = (el, allowed) => [...el.attributes].every(x => allowed.includes(x.name));
  function target() {
    if (closed || initial !== location.href || document.contentType !== "text/html"
        || !document.body || tags(document.body) !== "MAIN" || document.title !== "P6 fixture login") return null;
    const main = document.body.firstElementChild;
    if (!visible(main) || !attrs(main, []) || tags(main) !== "H1 P FORM") return null;
    const [heading, account, form] = main.children;
    if (!plain(heading) || !visible(heading) || heading.innerText !== "Fixture login" ||
        !plain(account) || !visible(account) || !/^fixture-[0-9a-f]{8}$/.test(account.innerText) ||
        !attrs(heading, []) || !attrs(account, []) || !visible(form) || !attrs(form, ["method","action"]) ||
        form.getAttribute("method") !== "post" || form.getAttribute("action") !== "/p6/" + match[1] + "/login" ||
        form.action !== initial || tags(form) !== "BUTTON") return null;
    const b = form.firstElementChild;
    if (!b || !visible(b) || !plain(b) || !attrs(b, ["name","value"]) || b.disabled || b.form !== form ||
        b.type !== "submit" || b.name !== "intent" || b.value !== "use-fixture" || b.innerText !== "Sign in to the fixture")
      return null;
    return b;
  }
  if (!target()) return;
  try {
    const port = browser.runtime.connectNative("p6signin");
    port.onDisconnect.addListener(() => { closed = true; });
    port.onMessage.addListener(request => {
      if (used || closed || !request || Object.keys(request).length !== 1 || request.kind !== "press") return;
      used = true;
      const b = target();
      if (!b) {
        port.postMessage({kind:"refused"});
        return;
      }
      b.addEventListener("click", () => port.postMessage({kind:"clicked"}), {once:true, capture:true});
      b.click();
    });
    port.postMessage({kind:"ready"});
  } catch (_) {}
})();
