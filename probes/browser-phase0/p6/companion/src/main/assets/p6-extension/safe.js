// Pull only. No background API, page message listener, eval, cookie/storage access,
// network API, URL payload, arbitrary selector, HTML export, or automatic replay.
(() => {
  "use strict";
  const local = "http://127.0.0.1:8765";
  const fixture = /^\/p6\/([0-9a-f]{16})\/(dispatch|labels|receipt|trails|map)$/;
  const maps = /^\?route=(north|south)-(day|night)$/;
  const route = fixture.exec(location.pathname);
  if (window !== top || location.origin !== local || !route || location.hash ||
      (route[2] === "map" ? !maps.test(location.search) : location.search !== "")) return;
  const original = location.href, prefix = "/p6/" + route[1] + "/", page = route[2];
  const cap = value => typeof value === "string" && /^[A-Za-z0-9._:+\/=-]{1,128}$/.test(value);
  const validId = id => cap(id) || (Number.isSafeInteger(id) && id >= 0);
  const randomRef = () => Array.from(crypto.getRandomValues(new Uint8Array(16)),
                                      x => x.toString(16).padStart(2,"0")).join("");
  const must = test => { if (!test) throw new Error("unapproved view"); };
  const list = el => Array.from(el.children);
  const tag = el => el.tagName;
  const tags = el => list(el).map(tag).join(" ");
  const shapes = {
    dispatch:"H1 TABLE A", labels:"H1 FORM P", trails:"H1 NAV P P", map:"H1 P", receipt:"H1 P"
  };
  function attributes(el, allowed = "") {
    const names = allowed === "" ? [] : allowed.split(" ");
    must(Array.from(el.attributes, a => a.name).every(k => names.includes(k)));
  }
  function container(el) {
    must([...el.childNodes].every(n => n.nodeType === 1 ||
      (n.nodeType === 3 && n.textContent.trim() === "")));
  }
  function leaf(el) { must([...el.childNodes].every(n => n.nodeType === 3)); }
  function clean(text) {
    must(typeof text === "string" && text.length <= 400 && !/[\u0000-\u0008\u000b\u000c\u000e-\u001f\u007f\u202a-\u202e\u2066-\u2069]/.test(text));
    return text.replace(/\s+/gu, " ").trim();
  }
  const visible = el => el.getClientRects().length > 0 &&
    el.checkVisibility({visibilityProperty: true, opacityProperty: true});
  const sameOriginUrl = (el, attr) => {
    const raw = el.getAttribute(attr);
    must(typeof raw === "string" && raw.startsWith(prefix));
    const u = new URL(raw, original);
    must(u.origin === local && !u.username && !u.password && !u.hash &&
      raw === u.pathname + u.search);
    return u;
  };

  // Positive enrollment is NOT a document-supplied trust decision: Java also checks
  // run, host, exact path, top frame, session, private consent and the current Port.
  // This bounded grammar is for these specific trusted publisher templates, not a
  // prescription for sanitising arbitrary DOM. An unexpected child/attribute refuses
  // the WHOLE view; we never "redact" by searching for particular secret values.
  function inspect() {
    must(location.href === original && document.contentType === "text/html");
    const html = document.documentElement, head = document.head, body = document.body;
    must(html && head && body && tags(html) === "HEAD BODY");
    attributes(html, "lang"); attributes(head); attributes(body); container(head); container(body);
    for (const e of list(head)) {
      if (tag(e) === "TITLE") { attributes(e); leaf(e); continue; }
      must(tag(e) === "META");
      if (e.hasAttribute("charset")) {
        attributes(e, "charset"); must(/^utf-8$/i.test(e.getAttribute("charset")));
      } else {
        attributes(e,"name content"); must(e.name === "viewport");
      }
    }
    must(tags(body) === "MAIN");
    const main = body.firstElementChild;
    attributes(main, "data-p6-safe");
    must(main.getAttribute("data-p6-safe") === "1" && visible(main) && tags(main) === shapes[page]);
    container(main);
    const out = [], elements = new Map();
    function text(s) { const label = clean(s); must(label); out.push({role:"text", label}); }
    function interactive(el, role, name) {
      must(visible(el) && !el.disabled); const ref = randomRef();
      const node = {role, label:clean(name), ref}; must(node.label);
      if (role === "field") node.value = clean(el.value);
      elements.set(ref, {el,role, issuedValue:role === "field" ? el.value : null}); out.push(node);
    }
    for (const el of list(main)) {
      must(visible(el));
      if (tag(el) === "H1") { attributes(el); leaf(el); text(el.innerText); }
      else if (tag(el) === "P") {
        attributes(el, "role id"); leaf(el);
        must((el.getAttribute("role") === "status" && !el.id) ||
             (page === "trails" && el.id === "marker" && !el.hasAttribute("role")));
        text(el.innerText);
      } else if (tag(el) === "TABLE") {
        attributes(el); container(el); must(tags(el) === "CAPTION THEAD TBODY");
        const [caption,head,body] = list(el);
        attributes(caption); leaf(caption); must(visible(caption)); text(caption.innerText);
        const sizes = [];
        for (const [idx,part] of [head,body].entries()) {
          attributes(part); container(part); const rows = list(part);
          must(idx === 0 ? rows.length === 1 : (rows.length >= 1 && rows.length <= 32));
          for (const row of rows) {
            must(tag(row) === "TR" && visible(row)); attributes(row); container(row);
            const cells = list(row); must(cells.length >= 1 && cells.length <= 12);
            if (sizes.length) must(cells.length === sizes[0]); else sizes.push(cells.length);
            const fields = cells.map((c,i) => {
              must(tag(c) === (!idx || i === 0 ? "TH" : "TD") && visible(c));
              attributes(c, "scope"); leaf(c);
              must(!c.hasAttribute("scope") || ["row","col"].includes(c.scope));
              return clean(c.innerText);
            });
            text(fields.join(" | "));
          }
        }
      } else if (tag(el) === "FORM") {
        attributes(el,"method action"); container(el);
        must(el.getAttribute("method").toLowerCase() === "post" &&
          sameOriginUrl(el,"action").pathname === prefix + "save" && !new URL(el.action).search &&
          tags(el) === "LABEL LABEL BUTTON BUTTON BUTTON");
        const children = list(el);
        for (const [i,e] of children.entries()) {
          if (tag(e) === "LABEL") {
            attributes(e); must(tags(e) === "INPUT" && visible(e));
            const field = e.firstElementChild;
            attributes(field,"type name value"); must(field.type === "text" && e.control === field &&
              field.name === (i === 0 ? "public" : "reserve"));
            must([...e.childNodes].every(n => n === field || n.nodeType === 3));
            const name = [...e.childNodes].filter(n=>n.nodeType===3).map(n=>n.nodeValue).join(" ");
            interactive(field,"field",name);
          } else {
            attributes(e,"type name"); leaf(e);
            must(e.type === ["button","submit","reset"][i-2]);
            interactive(e,"button",e.innerText);
          }
        }
      } else if (tag(el) === "NAV" || tag(el) === "A") {
        const links = tag(el) === "A" ? [el] : list(el);
        if (tag(el) === "NAV") {
          attributes(el,"aria-label"); container(el); must(tags(el) === "A A A A");
        }
        for (const link of links) {
          attributes(link,"href"); leaf(link); const u=sameOriginUrl(link,"href");
          must(page === "dispatch" ? (u.pathname === prefix+"labels" && !u.search) :
            page === "trails" && u.pathname === prefix+"map" && maps.test(u.search));
          interactive(link,"link",link.innerText);
        }
      } else { must(false); }
    }
    must(out.length > 0 && out.length <= 48);
    return {out, elements};
  }

  let port;
  try { port = browser.runtime.connectNative("p6"); } catch (_) { return; }
  let epoch=null, refs=new Map(), prep=null, observer=null, dead=false;
  const invalidate = () => { refs.clear(); prep=null; };
  const stopObserve = () => {
    if (observer) observer.disconnect();
    observer=null;
    document.removeEventListener("input", invalidate, true);
    document.removeEventListener("change", invalidate, true);
    invalidate();
  };
  const reset = () => { epoch=null; stopObserve(); };
  const send = msg => { if (!dead) try { port.postMessage(msg); } catch (_) { dead=true; reset(); } };
  const result = (id,status,extra={}) => send({kind:"result", id, status, ...extra});
  const kill = () => { dead=true; reset(); };
  port.onDisconnect.addListener(kill);
  addEventListener("pagehide", () => { kill(); try { port.disconnect(); } catch (_) {} }, {once:true});
  // Independent count only, including a late submit after takeover. No target, page
  // data or epoch is read. There is no listener on either protected login or mixed page.
  document.addEventListener("submit", () => send({kind:"submit"}), true);
  function currentTarget(ref) {
    if (observer && observer.takeRecords().length) invalidate();
    // Autofill or script can change a value without a DOM mutation or input event.
    for (const e of refs.values()) {
      if (e.role === "field" && e.el.value !== e.issuedValue) { invalidate(); break; }
    }
    const target = refs.get(ref);
    if (!target || !target.el.isConnected || !visible(target.el) || target.el.disabled) return null;
    return target;
  }
  port.onMessage.addListener(req => {
    if (dead || !req || !validId(req.id)) return;
    const id=req.id;
    try {
      if (req.cmd === "reset") { reset(); return result(id,"OK"); }
      if (location.href !== original) { reset(); return result(id,"REFUSED"); }
      if (req.cmd === "grant") {
        if (!cap(req.epoch) || (epoch && epoch !== req.epoch)) return result(id,"REFUSED");
        epoch=req.epoch; return result(id,"OK");
      }
      if (!epoch || epoch !== req.epoch) return result(id,"STALE");
      if (req.cmd === "snap") {
        stopObserve();
        // No DOM export, observer or handles exist until an explicit granted read.
        const {out,elements} = inspect();
        observer=new MutationObserver(invalidate);
        observer.observe(document.documentElement, {childList:true, subtree:true, attributes:true, characterData:true});
        document.addEventListener("input", invalidate, true); document.addEventListener("change", invalidate, true);
        refs=elements; return result(id,"OK",{nodes:out});
      }
      if (req.cmd === "prepare") {
        if (prep) return result(id,"REFUSED");
        const target=currentTarget(req.ref);
        if (!target) return result(id,"STALE");
        const isField=target.role === "field";
        if (isField ? (req.op !== "set" || typeof req.value !== "string" || req.value.length>80 ||
          /[\u0000-\u001f\u007f]/.test(req.value)) : req.op !== "activate") return result(id,"REFUSED");
        prep={id,epoch,ref:req.ref,target,value:isField ? req.value : null};
        const isSubmit=target.role === "button" && target.el.type === "submit";
        return result(id,"ARMED",{isSubmit,willNavigate:isSubmit || target.role === "link"});
      }
      if (req.cmd === "fire") {
        const p=prep;
        if (!p || p.id !== req.prepared || p.epoch !== epoch || currentTarget(p.ref) !== p.target)
          return result(id,"STALE");
        // Last Gecko-side check immediately before dispatch. There is no await or
        // queued callback between burning the prepared operation and activating it.
        const el=p.target.el;
        stopObserve();
        if (p.target.role === "field") {
          el.value=p.value;
          el.dispatchEvent(new Event("input",{bubbles:true}));
          el.dispatchEvent(new Event("change",{bubbles:true}));
          return result(id,"OK");
        }
        // Seen at the actual target BEFORE its default navigation can close the port.
        // OK means click event entered this element, never a successful server write.
        let seen=false;
        const clicked=() => { seen=true; result(id,"OK"); };
        el.addEventListener("click",clicked,{capture:true,once:true});
        try { el.click(); } finally { el.removeEventListener("click",clicked,true); }
        if (!seen) result(id,"UNCERTAIN");
        return;
      }
      return result(id,"REFUSED");
    } catch (_) {
      stopObserve(); return result(id,"REFUSED");
    }
  });
  send({kind:"ready"});
})();
