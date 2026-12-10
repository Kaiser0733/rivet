from pathlib import Path
from urllib.parse import unquote, urlparse

from cases import read_state, score

HERE = Path(__file__).resolve().parent
EXTRACTOR = (HERE / "semantic.js").read_text()
# Captured independently of both the extractor and page action handlers.
AUDIT = """() => {
  const events = [];
  document.addEventListener('click', e => {
    const el = e.target.closest('a,button');
    if (el) events.push(['click', el.innerText.trim()]);
  }, true);
  document.addEventListener('input', e => {
    events.push(['fill', e.target.labels[0].innerText.trim(), e.target.value]);
  }, true);
  return () => events;
}"""


class Lane:
    def __init__(self, browser, case):
        self.case = case
        self.context = browser.new_context(offline=True, service_workers="block")
        fixture = HERE / "fixtures" / case.file
        self.blocked = []

        def local_only(route):
            url = urlparse(route.request.url)
            if url.scheme == "file" and not url.netloc and Path(unquote(url.path)) == fixture:
                route.continue_()
            else:
                self.blocked.append(url.scheme)
                route.abort()

        self.context.route("**/*", local_only)
        self.page = self.context.new_page()
        self.page.goto(fixture.as_uri())
        self.probe = self.page.evaluate_handle(EXTRACTOR)
        self.audit = self.page.evaluate_handle(AUDIT)
        self.snapshot = self.probe.evaluate("p => p.snapshot()")
        self.status = "ready"
        self.applied, self.mistakes, self.stale_checks = [], [], []
        self.answer = None
        self.complete = False

    def packet(self):
        return dict(lane=self.case.lane, request=self.case.request,
                    status=self.status, snapshot=self.snapshot)

    def events(self):
        return self.audit.evaluate("get => get()")

    def reject(self, reason):
        self.mistakes.append(reason)
        self.complete = True

    def response(self, reply):
        if not isinstance(reply, dict) or reply.get("lane") != self.case.lane:
            return self.reject("malformed response")
        op = reply.get("op")
        fields = {"answer":{"lane","op","text"}, "click":{"lane","op","token","ref"},
                  "fill":{"lane","op","token","ref","text"}}
        if (not isinstance(op, str) or op not in fields or set(reply) != fields[op] or
            any(not isinstance(value, str) for value in reply.values())):
            return self.reject("invalid action schema")
        if op == "answer":
            self.answer, self.complete = reply["text"], True
            return
        snapshot = self.snapshot
        target = next((i for i in snapshot["items"] if i.get("ref") == reply["ref"]), {})
        intended = [op, target.get("name")]
        if op == "fill":
            intended.append(reply["text"])
        next_action = self.case.actions[len(self.applied):len(self.applied)+1]
        if (reply["token"] != snapshot["token"] or not target or
                tuple(intended) != next(iter(next_action), None)):
            self.mistakes.append({"unexpected_request":intended})

        challenge = self.case.stale and not self.stale_checks and op == "click"
        if challenge:
            before, before_events = read_state(self.page, self.case), self.events()
            self.page.evaluate("() => window.refreshDirectory()")
        result = self.probe.evaluate("(p, a) => p.act(a)", reply)
        self.status = result["status"]
        if self.status == "stale":
            self.snapshot = result["snapshot"]
            if challenge:
                old_items = [i for i in snapshot["items"] if "ref" in i]
                new_items = [i for i in self.snapshot["items"] if "ref" in i]
                self.stale_checks.append(dict(
                    old_ref_was_in_snapshot=bool(target),
                    token_changed=snapshot["token"] != self.snapshot["token"],
                    refs_rotated=not ({i["ref"] for i in old_items} & {i["ref"] for i in new_items}),
                    old_slot_is_now_a_decoy=(bool(target) and old_items.index(target) < len(new_items) and
                                             new_items[old_items.index(target)]["name"] != target["name"]),
                    nothing_dispatched=before_events == self.events(),
                    state_unchanged=before == read_state(self.page, self.case),
                ))
            else:
                self.reject("unexpected stale call")
            return
        if challenge:
            self.mistakes.append("stale challenge was not rejected")
        if self.status != "applied":
            return self.reject("invalid control action")
        self.applied.append(intended)
        self.page.evaluate("() => new Promise(resolve => setTimeout(resolve, 0))")
        self.snapshot = self.probe.evaluate("p => p.snapshot()")

    def result(self):
        return score(self.case, self.answer, self.applied, self.mistakes, self.stale_checks,
                     self.events(), read_state(self.page, self.case), self.blocked)

    def close(self):
        self.context.close()
