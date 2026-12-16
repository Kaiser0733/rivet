# Chess board and turn controls

This screen and the turn implementation ship together. They replace the older
per-move request and cost card, not the API or approval rules for normal chat.

## Play a game

1. Pick a saved API and an opponent. The picker explains automatic replies
   and possible charges before selection. Selecting does not send a position.
   Without an API, add one in Settings and refresh.
2. Tap e2, then e4. Legal destinations and the last move have different
   highlights. Black starts automatically; the elapsed clock and Cancel
   replace the idle turn label. A promotion starts the turn only after the
   piece is chosen. An approval waiting in the main task takes precedence.
3. Rotate while Black thinks. The score moves to the right in landscape;
   the board and in-flight turn belong to the same game. Returning from a
   real pause, cancellation or cold start never sends a move on its own.
4. Cancel or simulate a timeout. The last legal position remains. Retry
   sends it once. In Game options, switch opponent to keep the board, or
   confirm Resign or New game. Position and the move list are local reads.
5. After e4 d5 exd5 Nf6, the lower bar shows a captured pawn and +1.
   Material comes from the current pieces; captures and notation follow
   the legal move log, including en passant and promotion. The local bar
   says “You” rather than disclosing an account ID.
6. A vision model gets a board-only PNG made from the current position,
   not a window capture. It shares the human board's pieces, coordinates
   and orientation, without selection hints, player names or other UI.

## What was checked

- Overlaying ChessPhoneUiJiTTest on 14d56d3c failed four of five cases.
  The previous screen lacked the automatic-turn disclosure, the new
  player bar and the automatic request needed to cancel or switch.
  The duplicate-name control already passed.
- The local Kotlin/Compose overlay includes the companion turn changes.
  ChessPhoneUiJiTTest, ChessScreenTest, ChessLayoutJiTTest, ScoreSheetTest
  and ChessBoardPngTest cover the interaction paths above, including one
  loopback request while resizing twice, and decoded e2/e4 board pixels.
- The resize check also caught a 2 dp board shift before the Cancel row
  got a stable minimum height. A later restore-caption check failed on the
  screen without the caption and passed with a seeded White-to-move
  notice and zero requests. This UI fixture does not cover the store.
- Native Robolectric API 35 renders were compared with the supplied board
  reference. The square board fills the short axis on a 720×1440 phone,
  1600×780 landscape phone, 720×1080 tablet and 960×640 landscape tablet.
  The initial position, captures, thinking and timeout were also inspected.
  The board has no enclosing card. The move list scrolls independently;
  narrow windows keep its button rather than squeezing the board.
- Concentric corners: the rail, menu and captured pieces have their own
  surfaces; no second frame or clipped inner border surrounds the squares.

Host checks used local game fixtures, not live providers. A layout resize
is not physical Activity recreation. Check device rotation during a real
turn, leaving and reopening, touch targets, text scale and system insets
on the next authorized phone build. No APK was made for these checks.
