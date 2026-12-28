# mykb 0.1.0 alpha

Android 9+ keyboard, Qt 6 desktop suggestions and a paired Centeral clipboard. Alpha builds keep version 0.1.0 and increment Android's internal build number. No migrations or compatibility guarantees.

## Type

- **Android**. Open mykb, enable it in Android input settings, select it and tap the test field. Swipe over letters or tap keys. Hold letters for accents and symbols. Slide on Space for the cursor. Tools includes Undo, Redo and Float. Drag the floating grip to move. Landscape splits the letter rows.
- **DC**. Use the keyboard or type in the field. Tab accepts and cycles. Escape cancels. Alt+1 through Alt+3 select directly. Backspace immediately after automatic correction restores the original word. The mic button starts and stops dictation.
- **Speech**. DC Settings downloads and selects US or Indian English Vosk models. Requires x86-64 Linux and pw-record. Android uses an on-device recognition service on API 31+. Model download requires API 33+ and service support.
- Other Qt 6 Widgets apps. Start a fresh process with `desktop/with-mykb executable [args]`. Ctrl+Alt+K toggles floating keys. Ctrl+Alt+D toggles dictation. The plugin handles standard QLineEdit, QTextEdit and QPlainTextEdit fields. Only use it with trusted apps and non-sensitive documents. Browsers, terminals, GTK, custom editors and existing processes are outside this integration.

## Connect

1. Start Centeral on both devices with the same linked account. Open **Settings** in mykb on DC. Wait for **Centeral ready**.
2. On CM open **Centeral** from the keyboard clipboard tool, enter the DC code, leave the manual port empty and tap **Connect through Centeral**. Allow provider access, tap Connect again and choose the linked DC.
3. If Centeral requests a connection grant, review mykb in Centeral and allow outgoing TCP for that DC and tunnel `mykb`. Reconnect. The manual port is for an existing trusted persistent Centeral listener.
4. Open the keyboard clipboard tool. Choose **Phone** or **DC**. Tap a clip on Android or select Insert on DC. Use the arrow to copy between devices. Keep the DC window focused to accept phone writes on Wayland. Pairing stays active when the Android settings screen goes into the background while its activity lives. Android applies incoming writes when mykb has focus or a non-password keyboard is open. Clearing the selection keeps history. Disconnect before changing devices.

DC publishes 127.0.0.1:41657 through the Centeral SDK while running. A fresh desktop session code combines a TLS fingerprint prefix and pairing secret. Keep it private. Android checks the certificate before sending text. DC reads the mywm index and referenced blobs without editing them. Newer and Older page through batches of 12 references. PNGs, invalid UTF-8, missing files and clips over 2048 UTF-16 units are skipped. Android keeps 12 distinct recent text clips in memory and skips Android-marked sensitive content. Unmarked clips may contain secrets. Both current devices exchange text when paired. No automatic overwrites.

## Learning

The English predictor uses PicoAgent's Witten-Bell count interpolation and 256-word recency cache from target_architecture_keyboard_20261119.py at 84d4be580. Personal learning defaults on. Each side keeps 2048 examples locally, up to three words per example. Ordinary completions count once, single-edit corrections twice and accepted suggestions three times. The Romanized Hindi and Punjabi seed in mixed.txt supplies common words and phrases. It has limited coverage.

The spelling classifier is a 12-16-8-1 neural network trained by train_correct.py. Explicit choices and immediate rejections train a bounded local output layer. Backspace after a correction also blocks the rejected spelling and increases the threshold by .02. Choosing a correction lowers it by .002. The initial threshold is .985. Every hundredth eligible opportunity may try a score up to .015 below the current threshold, with a .94 floor. Scores are model outputs, not measured probabilities. Silence is unlabelled.

Android also retrains a LIBLINEAR candidate ranker. Both clients use a FUTO gesture ranker trained by train_swipe.py, with local adjustments when an alternative is chosen. Explicitly sensitive Android and Qt fields are excluded. An app can mislabel a field.

Dictionary sync exchanges up to 512 word or typo pairs and their bounded weights. These may reveal personal words. Surrounding phrases stay local. Peers replace snapshots, never re-export imported weights, and skip incompatible model IDs. The sync aggregates counts. Neural and swipe adjustments stay local. Disable dictionary sync on the phone for clip-only transfer. Forget learning on both sides to remove both contributions. Bump both model IDs when changing the base counts or scoring scheme.

## Build and test

Clone with submodules. Use JDK 21, Android SDK 37, Build Tools 37.0.0 and Python 3. Set ANDROID_HOME. Run `./gradlew :app:testDebugUnitTest :app:assembleRelease`. The personal build uses the local debug signing key.

On Linux install Qt 6.4+ Widgets, Network and Test, C++20, pkg-config, OpenSSL, Rust and desktop-file-utils. Build in place with `desktop/bridge/build && desktop/build && desktop/check && desktop/install`. The bridge requires access to SmallThingz/centeral. Run `.tmp/target/release/mykb-centeral check` to check discovery. Test fixtures use temporary state and synthetic clips.

The public English seed is generated by seed.py from Project Gutenberg editions 11, 55, 1661 and 1342, plus the bundled chat phrases. No multilingual model ZIP is required.
