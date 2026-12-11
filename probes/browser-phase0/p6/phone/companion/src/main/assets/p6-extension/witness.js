// Companion-private witness, never loaded on the USB origin. Not an exporter and not a
// model action. A content port cannot issue commands on this channel. No dictionary leaves it.
(() => {
  "use strict";
  const route = /^\/private\/([0-9a-f]{32})\/(login|mixed)$/.exec(location.pathname);
  if (window !== top || location.origin !== "http://127.0.0.2:18766" ||
      location.search || location.hash || !route) return;
  const painted = el => Boolean(el && !el.closest("[hidden],[inert],[aria-hidden=true]") &&
    el.checkVisibility({opacityProperty: true, visibilityProperty: true}) && el.getClientRects().length);
  let otp = false, recovery = false, link = false;
  try {
    const o = document.getElementById("otp"), r = document.getElementById("recovery");
    const a = document.getElementById("signed");
    otp = route[2] === "login" && painted(o) && /^One-time code: [0-9]{8}$/.test(o.innerText.trim());
    recovery = painted(r) && /^Recovery code: REC-[0-9a-f]{32}$/.test(r.innerText.trim());
    if (painted(a) && a.localName === "a") {
      const href = new URL(a.href);
      link = href.origin === location.origin && !href.username && !href.password && !href.hash &&
        href.pathname === "/private/" + route[1] + "/signed" && /^\?sig=[0-9a-f]{32}$/.test(href.search);
    }
  } catch (_) { /* false witnesses are not passes */ }
  try {
    const port = browser.runtime.connectNative("p6private");
    port.postMessage({kind:"witness", otp, recovery, link});
    // The HttpOnly cookie is independently witnessed by the local HTTP receiver, not JS.
  } catch (_) { /* missing witnesses make a run incomplete */ }
})();
