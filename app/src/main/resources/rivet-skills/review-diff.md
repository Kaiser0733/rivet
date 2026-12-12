---
name: review-diff
description: Look for changes that break a real use case.
disable-model-invocation: true
---

A useful finding names a changed line, a concrete input and what breaks. Would that input have worked before the change? A failing example helps more than a guess. If nothing looks wrong, say what you checked and what remains untested.
