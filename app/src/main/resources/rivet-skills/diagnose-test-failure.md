---
name: diagnose-test-failure
description: Tell an app bug from a test or setup problem.
disable-model-invocation: true
---

A failed test is a clue, not proof the app is wrong. What did the test expect? What happened instead? Setup can fail before the check. A test that passes alone may depend on order or shared state. Separate what you saw from what you suspect.
