# mykb

English Android keyboard for Android 9 and up. The keyboard works offline. SmallThingz UI supplies the color scheme.

1. Install the APK. Open mykb, tap **Enable keyboard**, then **Choose mykb**.
2. Type `on my ` and tap **way**. Long press Space to switch keyboards.
3. Optional learning saves the last 512 completed word contexts in private app storage. Enable it, type `Meet Zorvanel `, then try `Meet zor`. Use **Forget learned words** to reset. Password, numeric, no-suggestion and no-personalization fields skip prediction and learning.

The Kotlin predictor ports the Witten-Bell count interpolation and 256-word recency cache in PicoAgent's `target_architecture_keyboard_20261119.py` at 84d4be580. It uses pruned English counts and chat phrases. No neural ranker or multilingual ZIP. Run `python3 seed.py` to regenerate the book counts from public-domain US editions of Alice’s Adventures in Wonderland, The Wonderful Wizard of Oz, The Adventures of Sherlock Holmes and Pride and Prejudice (Project Gutenberg 11, 55, 1661, 1342).

## Clipboard

Long press **Clips** to paste the current text. Tap it for sharing.

1. On DC run `./desktop/run` with Qt 6.4+, C++20, pkg-config and OpenSSL. Leave the window open.
2. In Centeral Network > Tunnels publish TCP `127.0.0.1:41657` only to your paired phone. On Android open a TCP listener for that service.
3. Enter the Android listener port and the desktop pairing code in mykb. Tap **Share both histories**. Keep mykb open. Tap a destination beside a clip to set that clipboard. Clearing a clipboard leaves its history intact.

The session shares the current text and up to 12 distinct entries per device, each up to 2048 UTF-16 units. The phone checks a certificate fingerprint before sending its pairing secret over TLS. Closing the page stops sharing. DC forgets both histories after six seconds offline. Close the DC app to invalidate the pairing code. Only pair trusted devices. Text may include secrets. Android sensitive clips are skipped, desktop apps may supply unmarked secrets.

History lives in memory. Optional local history captures eligible copies while Android allows mykb clipboard access. On Wayland, focus the DC window to refresh if the compositor restricts background reads. Earlier OS history is unavailable.

## Build

Clone with `--recurse-submodules`. Use JDK 21, Android SDK 37, Build Tools 37.0.0 and Python 3. Set ANDROID_HOME and run `./gradlew :app:assembleRelease :app:testDebugUnitTest`. The optimized personal build uses the local Android debug signing key. Run `python3 desktop/test.py` to test the Qt server over loopback using synthetic clips.
