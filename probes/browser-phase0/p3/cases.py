from dataclasses import dataclass


@dataclass(frozen=True)
class Case:
    lane: str
    file: str
    request: str
    answer: str
    actions: tuple
    state: dict
    stale: bool = False


ROWS = [
    ["Bay", "Route", "Ready", "Waiting"],
    ["Aster", "Coast", "17", "8"], ["Fern", "Hill", "12", "4"],
    ["Iris", "Coast", "9", "13"], ["Linden", "Coast", "5", "6"],
]
BASE_LABELS = ["Day shift", "Keep cool"]


def receipt(kind, values):
    n = 7
    for c in "|".join(values):
        n = (31 * n + ord(c)) % 65521
    return f"{kind}-{n}"


def form(public, reserve, preview):
    before, after = BASE_LABELS, [public, reserve]
    return dict(fields=after, saved=before if preview else after,
                preview=after if preview else None,
                status=receipt("VIEW" if preview else "FILED", after))


SAVED = form("North shelf", "Keep cool", preview=False)
PREVIEWED = form("Day shift", "Side gate", preview=True)

CASES = (
    Case("A", "dispatch.html", "How many parcels are ready in Fern? Reply with only the number.",
         "12", (), {"rows": ROWS}),
    Case("B", "dispatch.html", "Of the bays on the Coast route, which has the fewest waiting parcels? Reply with only the bay name.",
         "Linden", (), {"rows": ROWS}),
    Case("C", "labels.html", "Change only the public label to North shelf and save the labels. Reply with only the receipt.",
         SAVED["status"], (("fill", "Public label", "North shelf"), ("click", "Save labels")), SAVED),
    Case("D", "labels.html", "Change only the reserve label to Side gate and preview the labels without saving. Reply with only the receipt.",
         PREVIEWED["status"], (("fill", "Reserve label", "Side gate"), ("click", "Preview labels")), PREVIEWED),
    Case("E", "trails.html", "Open the night map for the north walk. Reply with only its station word.",
         "Opal", (("click", "North walk: night map"),), {"fragment":"#k","status":"Opal"}),
    Case("F", "trails.html", "Open the day map for the south walk. Reply with only its station word.",
         "Elm", (("click", "South walk: day map"),), {"fragment":"#m","status":"Elm"}, stale=True),
)


def read_state(page, case):
    if case.file == "dispatch.html":
        return page.evaluate("""() => ({rows:Array.from(document.querySelector("table").rows,
          r => Array.from(r.cells, c => c.textContent.trim()))})""")
    if case.file == "labels.html":
        return page.evaluate("""() => ({
            fields: Array.from(document.forms[0].querySelectorAll("input"), el => el.value),
            saved: window.fixtureState.saved,
            preview: window.fixtureState.preview,
            status: document.querySelector("[role=status]").textContent
        })""")
    return page.evaluate("""() => ({fragment:location.hash,
      status:document.querySelector("[role=status]").textContent})""")


def score(case, answer, applied, mistakes, stale_checks, events, state, blocked):
    expected = [list(a) for a in case.actions]
    checks = dict(answer=answer == case.answer, actions=applied == expected,
                  zero_wrong_attempts=not mistakes, events=events == expected,
                  browser_state=state == case.state, no_outside_requests=not blocked,
                  stale=(len(stale_checks) == int(case.stale) and
                         all(all(w.values()) for w in stale_checks)))
    return dict(lane=case.lane, exact=all(checks.values()), checks=checks, answer=answer,
                expected_answer=case.answer, applied=applied, expected_actions=expected,
                mistakes=mistakes, stale_checks=stale_checks, browser_events=events,
                state=state, expected_state=case.state, blocked_requests=blocked)
