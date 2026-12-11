# Word Royale

Native Android game (Kotlin + Jetpack Compose). Solo, simulated bots, or 2-6 players over Hotspot / Wi-Fi LAN.

## Rules
- The board is a solid rectangle of letters (6x6 up to 100x100). Every cell holds a letter.
- Hidden words wind and twist across the board. Paths only step left, right, up or down (no diagonals),
  never revisit a cell, never run more than 3 cells in a straight line and never touch themselves (clean snaking lines).
- Drag through neighbouring letters (left, right, up, down). Dragging back onto the previous cell undoes the last letter.
- Any dictionary word of 4+ letters scores when traced forward, once per game (first player to find it). Some words are also hidden in the board; the game ends when all hidden words are found, the timer runs out, or Finish is pressed. The reverse spelling flashes red and scores nothing; a drag that is not a word flashes red too ("Not a word").
- Found words lock in the colour of the player who claimed them. Scores: 4 letters 40, 5 = 60, 6 = 90, 7 = 130, 8+ = 130 + 50 per extra letter.
- Your name is asked once and saved; use "Change" on the start screen to edit it.
- "Hint" (3 per game) outlines the whole path of one unfound word for 3 seconds.
- Pinch / two-finger drag to zoom and pan. "Reset View" refits the board.

## Royal Twist (Quad 5x5)
A second game on the start screen (**Game** -> *Royal Twist (Quad 5x5)*), next to the normal Word Royale. Solo, bots, Host and Join all work; a joining player plays whatever the host picked.
- A round is **4 sequential 5x5 boards**. Clear a board (all 5 words) and the next one appears; the round ends after board 4, when the timer runs out, or with Finish (Endless).
- **No filler letters:** all 25 cells of a board belong to its 5 words. Word lengths are 4, 5 or 6 and always add up to 25 (4+5+5+5+6, 4+4+5+6+6 or 5x5).
- The grid is cut into 5 winding paths (left / right / up / down, at most 3 cells in a straight line). Every word can be read along exactly one path (the generator rejects boards where it could be traced elsewhere).
- **Forward only:** a word scores only when traced along its own path from its first letter to its last. Tracing the same cells backwards flashes red and scores nothing; any other drag is "Not a word". No dictionary words score in this mode; scores per word are the same as in Word Royale.
- Words come only from `app/src/main/assets/quad_words.json` (`words4`, `words5`, `words6`; at most 1000 words in total, at least 30 per length, A-Z only). `QuadWordBank` checks the file on the first game. Same file on host and clients.
- Code: `engine/quad/QuadWordBank.kt` (word list), `engine/quad/QuadBoardGenerator.kt` (boards), `GameStyle` / `GameState.boards` in `Models.kt`, the forward-only rule and board advance in `WordValidator.kt`.

## Word lists (`app/src/main/assets`)
- `targets.json` - the pool the hidden words are drawn from: common words, 4-8 letters, no profanity / violence / drugs / sex.
- `valid.json` - every word that scores (4+ letters, inflections included). The generator also checks it, so no word can be
  read in a straight row or column by accident. `targets.json` is always a subset of it.
- Host and clients must ship identical files (same APK version); the START packet carries a board hash, and a mismatch shows "App version mismatch".
- `quad_words.json` - the small word list of Royal Twist only (see above); it is independent of `targets.json` / `valid.json`.
- Regenerate both with `tools/build_word_assets.py` (see its docstring). `valid.json` is derived from SCOWL data, see `NOTICE-valid-words.txt`.

## Build
Every push to `main` builds a debug APK via GitHub Actions and publishes it under **Releases -> Latest build**.
Open that page on your phone, download `WordGridBattleRoyale.apk` and install it (allow "Install unknown apps" for your browser).

Local build: open the folder in Android Studio (JDK 17) and press Run.
