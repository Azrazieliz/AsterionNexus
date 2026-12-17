# Isolated Library native lab, exact proposal 01–07

This only prepares or, when separately authorized, tests the experimental native Library component. No source receipt here demonstrates model quality, device use, qualification, activation or release readiness. The seven patches are read as Git blobs from the exact combined Nexus commit, not whatever files happen to be in the checkout.

    py -3.11 .\verify_library_native_series.py --nexus D:\repos\AsterionNexus --files D:\repos\.asterion --scratch D:\nexus-lab

The scratch directory must already exist and belong outside both working copies. The default command checks the exact two input objects, paired gitlink, seven patch blobs, per-step postimages, and all eight final file fingerprints; it writes two ephemeral, local-only Git commits under a new lab directory. It does not read QAIRT, compile, run tests, touch an active branch or phone, or publish anything. Keep the two source checkouts and their staged work as-is. The script refuses an unrecognized local source or changed manifest and never fetches a network remote.

Pinned source manifest SHA-256: `9f90f517847280b87ed24ba73518168360c6eebb5c3a0441f2acfb2004102515`.

When a separate Windows build is authorized, append `--compile --git-bash "C:\Program Files\Git\bin\bash.exe"` to the same command. The only required SDK archive input is the already owner-licensed, exact local ZIP via the original `QNN_SDK_ARCHIVE` setting and existing explicit `ASTERION_QAIRT_LOCAL_LICENSE_ACK=1`. Reuse the installed Android SDK API 36, NDK, JDK, Rust targets/dependencies and Vulkan headers; do not enter credentials or copy an SDK into a repo. No remote downloads, prepared-AAR reuse, release signing or installation. Cargo is locked and offline, and each required native test must report **exactly one** matching executed test rather than a zero-test success.

The original Nexus runtime builder and admission verifier check both ARM64 and x86_64 AAR members, exact class/JNI descriptors, dynamic ELF exports, linked libraries, QAIRT V81 assets, embedded receipts, hashes and source identity. The guarded local overlay changes only the candidate pin and adds the four exact Java methods and two JNI exports; it preserves the Creator and every other pre-existing gate. The host test includes 37 synthetic originals, AdamW state reopen, interrupted/repeated window replay and negative optimizer identity cases, not owner media. On success only the disposable lab gains a verified AAR and the matching local provenance record; no APK is produced.
