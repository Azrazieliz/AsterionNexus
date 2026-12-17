# Isolated Library native lab, exact proposal 01–09

This only prepares or, when separately authorized, tests the experimental native Library component. The linked marker detects a newer Java class paired with an older native library; it never grants learning authority. This lab checks its Android class descriptor and executable ELF symbol on both ABIs, not an installed app. No source receipt here demonstrates model quality, device use, qualification, activation or release readiness. The nine patches are read as Git blobs from the exact combined Nexus commit, not whatever files happen to be in the checkout.

    py -3.11 .\verify_library_native_series.py --nexus D:\repos\AsterionNexus --files D:\repos\.asterion --scratch D:\nexus-lab

The scratch directory must already exist and belong outside both working copies. The default command checks the exact two input objects, paired gitlink, nine patch blobs, per-step postimages, and all nine final file fingerprints; it writes two ephemeral, local-only Git commits under a new lab directory. It does not read QAIRT, compile, run tests, touch an active branch or phone, or publish anything. Keep the two source checkouts and their staged work as-is. The script refuses an unrecognized local source or changed manifest and never fetches a network remote.

Pinned source manifest SHA-256: `8a5ff6d2876d5bf099aa83e8a35a179b1760f319970162f07326325c5ead33e8`.

When a separate Windows build is authorized, append `--compile --git-bash "C:\Program Files\Git\bin\bash.exe"` to the same command. The only required SDK archive input is the already owner-licensed, exact local ZIP via the original `QNN_SDK_ARCHIVE` setting and existing explicit `ASTERION_QAIRT_LOCAL_LICENSE_ACK=1`. Reuse the installed Android SDK API 36, NDK, JDK, Rust targets/dependencies and Vulkan headers; do not enter credentials or copy an SDK into a repo. No remote downloads, prepared-AAR reuse, release signing or installation. Cargo is locked and offline, and each required native test must report **exactly one** matching executed test rather than a zero-test success.

The original Nexus runtime builder and admission verifier check both ARM64 and x86_64 AAR members, exact class/JNI descriptors, dynamic ELF exports, linked libraries, QAIRT V81 assets, embedded receipts, hashes and source identity. The guarded local overlay changes only the candidate pin and adds the five exact Java methods and three JNI exports; it preserves the Creator and every other pre-existing gate. The host test includes 37 synthetic originals, AdamW state reopen, interrupted/repeated window replay and negative optimizer identity cases, not owner media. On success only the disposable lab gains a verified AAR and the matching local provenance record; no APK is produced.

The Android phase writes QAIRT extraction and every unverified AAR file into private scratch on the lab volume. Only after the unchanged source/Java/JNI/ELF verifier reopens the exact AAR and the NDK package attests the licensed input archive does it publish the four-file `aar/` handoff by same-volume rename. Its checksum names the actual final AAR file. A normal failed attempt leaves a named log, cleans only its own scratch and does not create `aar/`; rerunning remains a fresh private attempt, not a bypass or an adoption of partial files.

### Host-only verification in an existing source-checked lab

After separate execution authorization, this runs only the four exact native Rust unit tests without rebuilding the source lab or using QAIRT, NDK, AAR or packaging:

    py -3.11 .\verify_library_host_tests.py --host-tests-only --prepared-lab "D:\nexus-lab\nexus-experimental-library-..."

Use `--cargo` and `--rustc` with absolute paths to the already installed Windows binaries if they are not on PATH. The launcher checks the original isolated receipt, exact Files/Nexus revisions, gitlink and native source fingerprints. It uses a new per-attempt test output directory in the same lab, with a 4 GiB free-space floor, no incremental/debug artifact growth by default, locked offline Cargo and native Windows target only. The original source-assembly or Android verification receipt is not changed. Four verified one-test runs produce `host-native-tests.json` with `androidAarVerified: false`; compilation or test failure leaves logs, not a success receipt. This is native source regression evidence, not Android or release evidence.
