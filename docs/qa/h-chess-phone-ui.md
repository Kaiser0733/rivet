# H phone repair · chess board and opponent picker

The board is the main surface. Use Rivet’s existing theme, **concentric-corners**
on the board tray, and one clear action to ask or stop. Tuck position commands
and request accounting behind labeled controls. No endpoint, fingerprint,
key, header value or stored account identifier belongs in a display label.

| State | Expected transition and what is visible | Sibling checks |
| --- | --- | --- |
| No opponent | Recognizable provider names, model count, expandable model search. Equal display names get a stable number within the list. | An empty API list explains where to add one; a provider with no remembered models still accepts an explicit ID. |
| Model selected | Board opens with White to move. The Black label shows the model and provider, not connection details. | Same original route and model ID picked, no API call before tapping Ask. |
| Black to move | The board stays in view; the request, cost status and controls are nearby, with one Ask action. | Approval, waiting/cancel, failure/retry, manual detail follow-up and game over are distinguishable. |
| Inspect, switch or restart | Position shows explicitly requested local data. Switch API uses the same game, New game confirms. | Rotation and font scaling still let the user reach every control; Back to chat remains visible. |

Do not switch provider silently, send on every move, conceal charges, move
the board optimistically, or change the API pin, turn window, rules or retry
budget. The source figures are the already verified H design references and
the actual existing screen; the three new numbered chess attachments were
not available in this checkout.

The owner reference photos showed a narrow board on a large portrait display,
endpoint metadata in both chooser and game, and a dead end after two replies.
The board now spans the phone (and caps at 640 dp on wide displays). The status
and board come first; model, cost and actions sit in one group. The existing
board colors and focus semantics remain. Fees are visible before a send.
Detailed limits and position data stay folded. When a request is in flight,
Switch API uses the recovery lane’s cancellation fence. The board and budget
stay in place; choosing again leaves a visible, explicitly billed Retry action.

## Checks

The same three UI flows on the original `621cee90` reject the new labeled
duplicate accounts and board state, and show Switch API disabled during a
loopback request (3/3 red). The candidate passed all three on the actual screen:
the duplicate selects its original provider and full model ID, the 360 dp / 1.5×
screen exposes the board, fee disclosure and position details without a POST,
and Switch API works during an active request without another POST. No approval,
retry or provider route was broadened in the UI layer.

The local overlay rebuilt the exact chess/Compose source and fixtures against
the cached H Android dependencies. 19/19 combined checks passed, including two
native Android graphic previews at 360 dp, dark and light with 1.5× text.
These are host views, not phone renders. No physical device, real API/account,
IME screenshots, signer, APK, CI, merge or release.
