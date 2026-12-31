# MyKb selected swipe supplement

Release remains on hold. Both clients leave approvedCatalogSha256 empty.
This prevents automatic network requests and offline activation. Only after
independent qualification and signature verification, pin the exact SHA256
of the signed catalog bytes in FrozenCCache.kt and frozen_c_qt.h in one
reviewed release change. Rebuild and verify cold and offline loading on
both platforms. Leave the unrestricted raw heads disabled.

Before release, verify the protected policy. Raw C loses known words on development data.
Only the third swipe alternative may change, after V1 commits. The typed
heads, automatic commit, first alternative and learning stay with V1.
The supplementary result must be outside the V1 bank and learned set and
must beat every V1 path cost. Drop results on editor or gesture changes.

Keep the official V1 catalog and assets unchanged. In private staging copy
V1 NOTICE.txt byte for byte and append complete provenance and license
texts for ESDB and all additional source material. Verify release,
source hashes, attribution, redistribution rights and license obligations
against the actual training inventory. A name check alone cannot do this.

After independent held-out approval run the private handoff catalog.py
with the staging directory and --prepare. The authorized existing Android
release signer signs the exact catalog.txt bytes including final LF using
SHA256withRSA (PKCS#1 v1.5), producing a detached 256-byte catalog.sig.
Re-run catalog.py without --prepare to verify. No private key belongs in
the workspace. Both loaders pin that certificate's public key and the
native reader pins the full pack identity. Only the following new files
belong under models/keyboard-model-c-v2 on official main, atomically and
without overwriting an existing generation.

- catalog.txt
- catalog.sig
- NOTICE.txt
- selected-c.pack

Verify staging cold load, tamper rejection, offline reopen, native ABI,
rendered choice selection and cancellation on both platforms before
promotion. Repeat against the published immutable paths on both hosts.
Record the full cpack2 digest and a successful C-only third choice and tap
in a synthetic editor. V1 availability alone cannot qualify activation.
Never include model bytes in an application package.
