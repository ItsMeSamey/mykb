# mykb 0.1.0 alpha

Android 9+ keyboard, Qt 6 desktop suggestions and a MySync clipboard. Alpha builds keep version 0.1.0 and increment Android's internal build number. No migrations or compatibility guarantees.

## Type

- **Android**. Open mykb, enable it in Android input settings, select it and tap the test field. Swipe over letters or tap keys. Hold letters for accents and symbols. Slide on Space for the cursor. Drag Backspace left to select words, slide back to reduce the selection, then release to delete. Long press defaults to 250 ms. Tools includes Undo, Redo and Float. Drag the floating grip to move. Landscape splits the letter rows. Layout toggles the number row. Open Tools → Resize and drag the grip. Portrait and landscape save separately. Only the uncovered navigation inset is reserved. Adaptive typing extends likely letters up to 15% into adjacent letter keys at the shared edge. It leaves the center of each key unchanged.
- **MyWM**. The private Wayland provider shows a three-word strip near the caret in text-input-v3 editors with a surrounding-text cursor. Use Tab to accept or cycle, Escape to restore. Space applies a confident spelling fix in a confirmed word. Press Backspace immediately to undo it and suppress that correction. The graphical keyboard can stay closed. For on-screen typing, use the keyboard icon in the mykb window or the Show floating keyboard launcher action, then focus an editor. Drag the top grip to move the panel. It stays in place as the caret moves. Close the panel with its close icon to keep just the hardware suggestions. Modified Tab, password fields, sensitive fields and selections are excluded. Apps that only consume raw keys, XWayland and editors that omit text-input context cannot use this path.
- **DC**. The main window contains a local draft for testing, clipboard transfers and dictation. Use the floating keyboard for other applications. Tab accepts and cycles. Escape cancels. Alt+1 through Alt+3 select directly. Backspace immediately after automatic correction restores the original word. The mic button starts and stops dictation.
- **Speech**. Hold Space on Android or Super+W in a supported MyWM editor. Release to finish. Slide Space before the hold delay for cursor movement. Each device selects its own offline model. See [models, downloads and benchmark results](desktop/SPEECH.md).
- Other Qt 6 Widgets apps. Start a fresh process with `mykb with executable [args]`. Ctrl+Alt+K toggles floating keys. Ctrl+Alt+D toggles dictation. The plugin handles standard QLineEdit, QTextEdit and QPlainTextEdit fields. Only use it with trusted apps and non-sensitive documents. Browsers, terminals, GTK, custom editors and existing processes are outside this integration.

Tap the MyKB icon at the top of Android settings for the installed version and repository. Key previews, glide typing, adaptive keys, autocorrect, clipboard history, learning and training sync are always enabled for supported fields. Speech models and suggestion preferences stay local to the device.

### Suggestions and clipboard

**Typing → Respect app suggestion settings** is local to each device. Android defaults to off. Fields that prohibit personalized learning get stock suggestions without training or clipboard history. Password fields stay excluded. Desktop defaults to on. Qt exposes an explicit opt-out. Wayland has no dedicated off flag, so MyKB treats Qt’s capitalization-only pattern as an opt-out and allows ordinary Chromium fields with missing or spelling-only hints.

On Android, select Phone or DC and tap the search icon to filter. The grid uses two columns in portrait, three in landscape and four from 720 dp in landscape. Tap a card to paste, hold it for transfer, pin it to keep it first or tap X to remove it. X on a DC item hides it on this phone.

## Connect

MySync handles network events. DC uses systemd user socket activation for phone requests and path watches for mywm history and local training changes. The background worker exits after 15 to 20 seconds of inactivity. MyWM continues running its local input method for hardware typing and dictation.

Use MySync account build 14+ exposing the dedicated keyboard provider on Android 14+ with the keyboard certificate registered at build time. Select mykb as the default keyboard, and explicitly review Keyboard Sync access in MySync. The receiver requires the existing signature permission. The provider checks the caller, certificate permission and selected IME. No extra foreground sync service or periodic network job runs in mykb.

A wake carries no clipboard text. MySync checks the account and device before opening one connection. The keyboard checks the TLS fingerprint and uses a per-process session value before transferring recent text or learning updates. Keep the DC window focused for clipboard writes to DC. Android skips locked-device wakes and clips marked sensitive. Current clipboards stay independent until you request a transfer.

## Learning

Android and DC run the same C++ neural engine. The three-word context model uses 12,288 tokens. A separate shared word encoder maps spelling, completion and timed gesture queries into 64 dimensions. All 80,700 bundled words compete with newly learned entries. The engine has no edit-distance gate or runtime typo table. A learned fusion layer uses neural scores, a prefix indicator, frequency and context. A second learned layer estimates whether to overwrite a token.

English and Latin-script text work best. The neural character input covers 20 English letters or apostrophes per word. Personal spelling storage accepts up to 32 letters with internal apostrophes. Other scripts can be stored but the encoder cannot distinguish their characters reliably.

The device keeps the last 2,048 examples and up to 256 swipe repairs. Explicit selections, manual replacements and rejected corrections update small output layers. The large pretrained weights stay fixed. Rejecting a correction also raises the threshold. Android and Qt exclude fields marked sensitive. Apps may mislabel fields.

Backspace immediately after a swipe removes the whole result. Tap a side suggestion to replace the swipe. In a supported field, each rejected attempt at the same position trains against the final word. Leaving the field clears unfinished retries.

Typing a word trains spelling and prefix prediction. A preceding word also creates a next-word example. Edits can supply a correction pair when the editor exposes the original word and its replacement at the same position. A rewrite can look like a spelling correction, so these examples are evidence, never mandatory replacements.

DC trains four 64 × 64 neural projections in batches of 128 examples from either device. The five base model files are shared within each independently versioned encoder generation. The keyboard remains usable without a model while a verified generation is acquired. MySync wakes the peer for sync. A phone batch contains 16,640 bytes of quantized training features before encoding. DC returns a versioned 32 KiB checkpoint. Retries reuse the batch ID. Incompatible encoder generations never share feature batches or checkpoints. Each generation keeps its own pending batches, acknowledgements and learned projection; a matching peer resumes that namespace without resetting raw personal examples.

Each side owns its last 2,048 examples. The devices compare SHA-256 hashes of their word and spelling counts on each eligible connection. Only mismatched snapshots transfer. Each device replaces the copy of its peer's contribution without re-exporting it. A missing phone snapshot on DC triggers a resend. An empty snapshot clears that device's contribution. The model hash also detects missing weights even when the revision matches.

Dictionary changes wake MySync independently of the 128-example training threshold. Android requests an hourly check on unmetered Wi-Fi to repair missed notifications. Android may defer it during sleep. Changes converge once both devices can connect and sync is enabled. Treat these and the training features as sensitive. They can reveal personal words. Raw phrases and swipe paths stay local.

Android exchanges model updates only over unmetered Wi-Fi. Cellular, metered Wi-Fi and unknown VPN routes defer transfers. When DC is unavailable Android can train provisionally while charging or at 40% battery or higher. Pending batches stay queued for DC. Its checkpoint replaces provisional weights after sync.

## Build and test

Clone with submodules. Use JDK 21, Android SDK 37, Build Tools 37.0.0, NDK 29.0.14206865, a Linux C++ compiler and Python 3. Set JAVA_HOME and ANDROID_HOME. On the existing signing host, set MYSYNC_AAR to the absolute path of the paired Android client AAR. Set MYSYNC_SHA256 from its independent release receipt. Keep the store on that host. From the checkout root run

```sh
set -eu
printf '%s  %s\n' "$MYSYNC_SHA256" "$MYSYNC_AAR" | sha256sum -c -
./gradlew --no-daemon -PmysyncClientAar="$MYSYNC_AAR" \
  :app:testDebugUnitTest :app:assembleRelease
apk=app/build/outputs/apk/release/app-release.apk
tools="$ANDROID_HOME/build-tools/37.0.0"
"$tools/zipalign" -c -P 16 4 "$apk"
cert=$(openssl x509 -in app/src/test/resources/centeral-release-public-cert.pem -outform DER | sha256sum)
signers=$("$tools/apksigner" verify --print-certs "$apk")
test "$(printf '%s\n' "$signers" | sed -n 's/^Signer #[0-9]* certificate SHA-256 digest: //p')" = "${cert%% *}"
"$tools/aapt2" dump badging "$apk" | grep "^package: name='app.itsmesamey.mykb'.*versionName='0.1.0'"
sha256sum "$apk"
```

For a private build host without the signing store, use the same verified
AAR and toolchain. With the Gradle dependencies, Robolectric SDKs and pinned
speech runtime already cached, run

```sh
./gradlew --offline -PmykbUnsignedHandoff=1 -PuiApplications=mykb \
  -PmysyncClientAar="$MYSYNC_AAR" :app:testDebugUnitTest :app:lintRelease :app:assembleRelease
sha256sum app/build/outputs/apk/release/app-release-unsigned.apk
```

This option disables local signing for debug and release even on the signing host. Transfer the unsigned APK privately,
verify its checksum on the signing host, and use the existing app signer.
Run the alignment, certificate and package checks above on the signed copy.
Only a verified signed package may be distributed or installed.

Check that the printed versionCode advances the installed build before distributing. For the opt-in cold V1 test run the same Gradle command with `-PmykbMainColdTest=1 :app:testDebugUnitTest --tests dev.mykb.ModelMainColdTest` in place of the two ordinary tasks.

On Linux install Qt 6.4+ Widgets, Network and Test, C++20, pkg-config, OpenSSL, Rust and desktop-file-utils. Build the installed release explicitly with `desktop/package-build`, then stage it with `desktop/install STAGING_ROOT`. The package installs one executable `/usr/bin/mykb`; `mykb ime` is the compositor-owned input method and `mykb wake` is a headless role. GUI/IME Qt code is a private shared library; model files and speech modules are non-executable resources. The package must depend on the standard Qt, Wayland, SQLite, xkbcommon, OpenSSL and Python runtimes. For developer-only QA use `desktop/bridge/build && desktop/build && desktop/check`; the developer runner does not rebuild on invocation. The desktop GUI links the installed MySync client library (`pkg-config mysync`) and opens the typed keyboard offer from its actual installed process. MySync owns the exact registration and authenticated Android recipient selection; the existing private keyboard tunnel remains encrypted. No SDK checkout or sync helper is built. After installing and linking the account, enable `systemctl --user enable --now mykb.socket mykb.path` and open mykb once. Use `systemctl --user is-active mykb.socket mykb.path` to check activation. The worker itself should be inactive when idle. Release builds exclude the fixture entry points and ordinary symbol tables. The desktop check builds a separate uninstalled optimized QA target with temporary state, a synthetic TLS identity and synthetic clips.

### MyWM integration

Use a MyWM build with the focus patch in desktop/mywm-focus.patch on 73a6567. Run the MyWM lifecycle test, then run `bash desktop/provider-build` with wayland-scanner, wayland-client and the wayland-protocols-misc 0.3.12 XML. Copy app/src/main/assets into .tmp/provider/assets before every test run. Run `python3 desktop/provider-test.py PATH_TO_MyWM` using the private nested Weston fixture. MyWM package 0.1.0-85 installs the compositor at /usr/bin/mywm and the root-owned provider and assets under /usr/lib/mywm/mykb. The packaged mywm-display.service sets MYWM_IME_EXEC. Keep MyWM’s existing user selection intact. No keyboard service drop-in is needed. The new compositor takes effect at the next session start. After that, run `systemctl --user restart mywm-keyboard` to replace only the provider. MyWM restarts a crashed provider automatically.

### Training

Run from the repository root with PyTorch 2.8, NumPy, orjson and CUDA. Use .tmp/lm for training inputs and checkpoints. See app/src/main/assets/NOTICE.txt for credits. Use Tatoeba's English sentences export as eng.bz2, futo-org/swipe.futo.org revision d71bf5fd7f45b3e7c2ed2d76a21b0dbd3b4ba566 with the JSONL files flattened, and norvig.com/ngrams/spell-errors.txt for evaluation only.

```sh
python train_language.py
python prepare_traces.py train.jsonl dev.jsonl test.jsonl swipe{2,3,4,5}.jsonl
python train_channels.py
python train_channels.py swipe wide
python refine.py
python export_model.py
python calibrate.py
cp .tmp/lm/wide.bin app/src/main/assets/trace.bin
cp .tmp/lm/refined.bin app/src/main/assets/letters.bin
python evaluate.py
c++ -O3 -std=c++17 engine/probe.cpp -o .tmp/probe
python evaluate_runtime.py
c++ -O3 -std=c++17 engine/benchmark.cpp -o .tmp/benchmark
.tmp/benchmark
```

Publish a validated immutable encoder release and update the official model catalog when replacing pretrained weights; no app release is required for the same supported binary format. Training used 15,494,766 next-token positions, 927,538 real training traces, simulated gestures and synthetic corruptions. Sentences are split by normalized text hash. Test windows shared with the small chat seed are excluded from reported context results.

| Evaluation | Examples | First | Top three |
| --- | ---: | ---: | ---: |
| Next word, known Tatoeba tokens | 143,177 | 22.4% | 35.8% |
| First three letters in context, known words longer than three | 5,000 | 77.0% | 90.0% |
| FUTO eligible test gestures including unknown words | 41,806 | 83.5% | 90.9% |
| Public spelling errors, deployed suggestion list | 6,000 | 34.7% | 47.2% |

The correction head alone retrieved 49.2% in three guesses on 37,982 public spelling pairs. The set was used during development. On 5,330 eligible misspellings in the runtime sample the default gate applied 165 changes, of which 145 were correct. Seven of 1,485 unknown FUTO tokens triggered unwanted changes. These results measure controlled inputs and do not estimate an individual typing error rate.

## License

MyKB's first-party code is licensed under the [MIT License](LICENSE). Third-party code, model and training-data material retain their original licenses and attribution. See [the data notice](app/src/main/assets/NOTICE.txt). Shared-library and toolchain components retain their own licenses.


### Independent predictor data

The official `models/catalog.json` names a numeric immutable generation directory `models/keyboard-model-vN/` on main containing exactly context.bin, letters.bin, trace.bin, fusion.bin, words.bin and their NOTICE.txt. Both platforms validate lengths, SHA-256 hashes and native model structure before publishing a complete disk generation. Desktop shares one per-user XDG data cache; Android shares one private no-backup cache between stock and personal handles. A compatible existing bundled v1 is imported at most once before the bundle is removed. A previously valid generation remains available offline or during an interrupted update.

Format 1 model identities use SHA-256 of the UTF-8 concatenation of each of the five weight files' `name:sha256\n` lines sorted by file name (NOTICE is validated separately). New encoders use `batch1-<full digest>`; the exact original v1 retains its historical ID `batch1-06b71c5e26474955`, with the verified digest pinned. Publish all six exact immutable generation files on main and verify their raw HTTPS lengths and hashes **before** updating the official catalog. Do not overwrite a generation or point a catalog to a different encoder under an existing model ID. Keep third-party model data notices with every generation. Predictor data is fetched independently and never included in an APK or installed desktop package.

Release builds use `~/.gradle/release.env` and `RELEASE_STORE_FILE` (default `~/.gradle/release.key`). Without the environment file, release APKs are unsigned.
