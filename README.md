# mykb 0.1.0 alpha

Android 9+ keyboard, Qt 6 desktop suggestions and a Centeral clipboard. Alpha builds keep version 0.1.0 and increment Android's internal build number. No migrations or compatibility guarantees.

## Type

- **Android**. Open mykb, enable it in Android input settings, select it and tap the test field. Swipe over letters or tap keys. Hold letters for accents and symbols. Slide on Space for the cursor. Drag Backspace left to select words, slide back to reduce the selection, then release to delete. Long press defaults to 250 ms. Tools includes Undo, Redo and Float. Drag the floating grip to move. Landscape splits the letter rows. Layout toggles the number row. Open Tools → Resize and drag the grip. Portrait and landscape save separately. Only the uncovered navigation inset is reserved. The adaptive option extends likely letters up to 15% into adjacent letter keys at the shared edge. It leaves the center of each key unchanged.
- **MyWM**. The private Wayland provider shows a three-word strip near the caret in text-input-v3 editors with a surrounding-text cursor. Use Tab to accept or cycle, Escape to restore. Space applies a confident spelling fix in a confirmed word. Press Backspace immediately to undo it and suppress that correction. The graphical keyboard can stay closed. For on-screen typing, use the keyboard icon in the mykb window or the Show floating keyboard launcher action, then focus an editor. The panel follows the caret and commits taps and swipes to that editor. Close the panel with its close icon to keep just the hardware suggestions. Modified Tab, password fields, sensitive fields and selections are excluded. Apps that only consume raw keys, XWayland and editors that omit text-input context cannot use this path.
- **DC**. The main window contains a local draft for testing, clipboard transfers and dictation. Use the floating keyboard for other applications. Tab accepts and cycles. Escape cancels. Alt+1 through Alt+3 select directly. Backspace immediately after automatic correction restores the original word. The mic button starts and stops dictation.
- **Speech**. Hold Space on Android or Super+W in a supported MyWM editor. Release to finish. Slide Space before the hold delay for cursor movement. Each device selects its own offline model. See [models, downloads and benchmark results](desktop/SPEECH.md).
- Other Qt 6 Widgets apps. Start a fresh process with `desktop/with-mykb executable [args]`. Ctrl+Alt+K toggles floating keys. Ctrl+Alt+D toggles dictation. The plugin handles standard QLineEdit, QTextEdit and QPlainTextEdit fields. Only use it with trusted apps and non-sensitive documents. Browsers, terminals, GTK, custom editors and existing processes are outside this integration.

## Connect

Start Centeral on linked devices and run mykb on DC. Android requests Centeral provider access. Allow mykb registration, linked device discovery, mykb.sync messages and the mykb tunnel in Centeral. No manual listener port or pairing code is needed.

DC sends the TLS fingerprint and a random session credential through Centeral to linked, non-revoked Android devices on the same account. Android checks the account and target before opening an app-owned Centeral forward, then verifies the server certificate. Never publish the DC listener outside loopback.

The keyboard can connect independently of the settings screen. Each phone connects to one advertising desktop at a time. The desktop displays the latest responding phone. Keep the DC window focused for clipboard writes to DC. Incoming phone writes wait for an active non-password keyboard. Recent clips can include sensitive content. Only Android clips marked sensitive are automatically excluded. Current clipboards remain separate until a transfer is requested.

## Learning

The English predictor uses PicoAgent's Witten-Bell count interpolation and 256-example cache with sparse context attention inspired by the PicoAgent support-attention trials. This adapts the count prior from target_architecture_keyboard_20261119.py at 84d4be580. Personal learning defaults on. Each side keeps 2048 examples locally, up to three words per example. Ordinary completions count once, single-edit corrections twice and accepted suggestions three times. The Romanized Hindi and Punjabi seed in mixed.txt supplies common words and phrases. It has limited coverage.

The spelling classifier is a 12-16-8-1 neural network trained by train_correct.py. Explicit choices and immediate rejections train a bounded local output layer. Backspace after a correction also blocks the rejected spelling and increases the threshold by .02. Choosing a correction lowers it by .002. The initial threshold is .985. Every hundredth eligible opportunity may try a score up to .015 below the current threshold, with a .94 floor. Scores are model outputs, not measured probabilities. Silence is unlabelled.

Android also retrains a LIBLINEAR candidate ranker. Both clients use a FUTO gesture ranker trained by train_swipe.py, with local adjustments when an alternative is chosen. Explicitly sensitive Android and Qt fields are excluded. An app can mislabel a field.

Dictionary sync exchanges up to 512 word or typo pairs and their bounded weights. These may reveal personal words. Surrounding phrases stay local. Peers replace snapshots, never re-export imported weights, and skip incompatible model IDs. Two-device federated averaging blends nine correction output parameters and six swipe adjustments by each device’s sample count, capped at 256 per task. Snapshots contain only local contributions. Each side rejects nonfinite, oversized, malformed and incompatible updates. Frozen network layers stay fixed. Gesture corrections retain word pairs and six feature differences locally. An immediate Backspace followed by a replacement at the same word boundary within 20 seconds supplies feedback even when the target was outside the three choices. Disable dictionary sync on the phone for clip-only transfer. Forget learning on both sides to remove both contributions. Bump both model IDs when changing the base counts or scoring scheme.

## Build and test

Clone with submodules. Use JDK 21, Android SDK 37, Build Tools 37.0.0 and Python 3. Set ANDROID_HOME. Run `./gradlew :app:testDebugUnitTest :app:assembleRelease`. The personal build uses the local debug signing key.

On Linux install Qt 6.4+ Widgets, Network and Test, C++20, pkg-config, OpenSSL, Rust and desktop-file-utils. Build in place with `desktop/bridge/build && desktop/build && desktop/check && desktop/install`. The bridge requires access to SmallThingz/centeral. Run `.tmp/target/release/mykb-centeral check` to check discovery. Test fixtures use temporary state and synthetic clips.

### MyWM integration

Use a MyWM build with the focus patch in desktop/mywm-focus.patch on 73a6567. Run the MyWM lifecycle test, then run `bash desktop/provider-build` with wayland-scanner, wayland-client and the wayland-protocols-misc 0.3.12 XML. Copy app/src/main/assets into .tmp/provider/assets before every test run. Run `python3 desktop/provider-test.py PATH_TO_MyWM` using the private nested Weston fixture. MyWM package 0.1.0-77 installs the compositor at /usr/bin/mywm and the root-owned provider and assets under /usr/lib/mywm/mykb. The packaged mywm-display.service sets MYWM_IME_EXEC. Keep MyWM’s existing user selection intact. No keyboard service drop-in is needed. The new compositor takes effect at the next session start.

### Gesture training

Use NumPy, SciPy, orjson and scikit-learn with train_gesture.py. All five FUTO training collections were read. Unsupported words, missing paths, incompatible layouts and extreme mismatches were excluded. The resulting 935,950 gestures supplied one positive and three negative candidates each. The 12-16-8-1 network scores the full path and three subpaths. Runtime adds the previous swipe.tsv linear score, personal weights and a bounded learned residual. The test split was used to compare variants. For a separate check, run `python3 train_gesture.py DATA --verify` with dev.jsonl set to the complete lines of the first 30,000,000 bytes. On 4,096 eligible gestures the top choice improved from 2,741 to 3,043. Adding a synthetic start point one key to the right changed those counts to 989 and 1,682.

The public English seed is generated by seed.py from Project Gutenberg editions 11, 55, 1661 and 1342, plus the bundled chat phrases. No multilingual model ZIP is required.
