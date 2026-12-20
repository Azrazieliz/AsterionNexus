# Owner Windows: restart an isolated ARM64 release

Use the existing Asterion Control Windows worker. This source is not an alternative executor, signer, or install mechanism. Do not start a second build while a previously queued command has an uncertain result.

From the already staged **isolated clean checkout**, select its full confirmed Nexus SHA, Files gitlink and Files tree. Mount the installed licensed Android SDK/NDK/JDK/Gradle and restored production release assets. Provide the existing QAIRT license acknowledgement and local SDK/archive through the established environment. The staged Files checkout must already be initialized at the exact pinned commit. Use separate absolute D: directories for artifact objects and native state if the system drive is constrained.

Example PowerShell invocation, substituting only values observed for this exact checkout and installed toolchain:

    python -B scripts/nexus_release_checkpoint.py --head $NexusSha --files $FilesSha --files-tree $FilesTree --work D:\AsterionNexusBuild\release-checkpoints --gradle $GradleBat --build-tools $AndroidBuildTools

This runs the existing native release coordinator, preserving its independent AAR/receipt digests and complete admission, then runs the offline JVM tests and normal Gradle release task on a package miss. A package hit still reopens and validates the exact APK, native AAR, compiled source revision and all production assets. Stage attempts retain success/failure, elapsed seconds, input identities and output hashes. An interrupted attempt does not erase the last complete record, and a per-owner Windows lock is shared across workpaths.

Signing remains an explicit step through the existing retained owner identity; this helper never opens a key/password or creates a new signer. After the authorized signer and existing Control transfer have both run, rerun with the exact additional inputs:

    --signed-apk $ExistingSignedApk --signer-sha256 $ObservedInstalledCert --installed-version $ObservedInstalledVersionCode --transfer-id $ExistingTransferId

The helper checks the retained signer digest, actual v2/v3 signature, unchanged unsigned/signed payload entries, newer installed-package identity, exact source, and the existing Control receipt for the signed hash and size. Omit `--transfer-id` to verify only the signature stage. No existing transfer ID or an unverified acknowledgement is not permission to start/replay one. Neither a package nor a transferred APK establishes installation or phone acceptance.

Offline regression: `python -B -m unittest discover -s scripts -p "test_nexus_release_checkpoint.py"`.
