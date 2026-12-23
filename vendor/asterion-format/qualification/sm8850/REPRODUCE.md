# Reproduce the standalone device qualification

## Environment observed
SM8850, SM-S948B, Android API 37, 4096-byte pages; Vulkan API device 1.4.295, Qualcomm Adreno 840 driver 0.842.19 build 089d643e2a, compiler E031.50.19.27; instance tools 1.4.354. CPU features include NEON, SVE2, SME, FP16, BF16, I8MM; no need to use CPU as a production neural inference fallback. 11350972 KiB total physical; 16777212 KiB swap; 168 GiB free storage at initial observation. 64 MiB synced write 918 MB/s; cached read 5.3 GB/s (not sustained physical UFS throughput).
Termux Google Play repository https://termux.net stable. Initial empty indexes fixed by apt-get update. Package simulation installed 23 new packages, no upgrades/removals. Exact observed probe versions: clang/llvm 21.1.8-2, ndk-sysroot 29-2, shaderc 2026.2 (glslang reported 16.2.0), vulkan-headers and vulkan-tools 1.4.354, vulkan-loader-android 29; aapt2 2.19, D8 3.3.20-dev+aosp5, apksigner 0.9, OpenJDK25.0.3. These are diagnostic tools, not a complete native product dependency lock.

## Commands (owner operates phone)
Install only with owner authorization using official repository. No root, system modifications or unverified libraries.
```sh
apt-get update
apt-get install clang shaderc vulkan-tools vulkan-headers vulkan-loader-android
apt-get install aapt2 apksigner d8 openjdk-21 zip curl
apt-get install openjdk-25
export JAVA_HOME="$PREFIX/lib/jvm/java-25-openjdk"
export PATH="$JAVA_HOME/bin:$PATH"
java -version; javac -version; d8 --version; apksigner version
```
OpenJDK21 aborted on Android 17: "Native registration unable to find class 'com/android/internal/protolog/ProtoLogNative'". Temporary -Xshare:off -XX:-UsePerfData did not work. Java25 succeeded. Java21 install is historical, not required for the proven Java25 path. Python is not installed and is not required for probes.

## Official SDK inputs
- Qualcomm QAIRT Community 2.50.40.260831, QNN core API 2.39, build v2.50.40.260831140417. Official download: https://softwarecenter.qualcomm.com/api/download/software/sdks/Qualcomm_AI_Runtime_Community/All/2.50.40.260831/v2.50.40.260831.zip ; landing page https://softwarecenter.qualcomm.com/catalog/item/Qualcomm_AI_Runtime_Community . Expected owner-measured archive SHA-256 e821833cff67b0c55a413c920658cf9132a92e06309b6c26900149fd1a8809da, 2.5G. This is an identity check against the owner's downloaded archive, NOT a Qualcomm-published independently authenticated checksum. Review LICENSE.pdf and applicable redistribution terms before product packaging. Do not commit proprietary binaries or headers.
- Google platform-35_r02.zip: https://dl.google.com/android/repository/platform-35_r02.zip ; SHA-256 0988cacad01b38a18a47bac14a0695f246bc76c1b06c0eeb8eb0dc825ab0c8e0 (matched downloaded archive; previously checked Google Perfetto dependency manifest). AAPT2 2.19 could not load its resource table; use API34 for resource linking only, API35 for Java and target SDK 35.
- Google platform-34-ext7_r03.zip: https://dl.google.com/android/repository/platform-34-ext7_r03.zip ; SHA-1 1f2e9478d6a7601425ceaa553311dc43191f103d (previously identified SDK metadata; successful build observed). SHA-1 here is an archive identity check, not modern signature authentication.
```sh
mkdir -p "$HOME/asterion-probe-sdk"
cd "$HOME/asterion-probe-sdk"
curl -fL --retry 3 https://dl.google.com/android/repository/platform-35_r02.zip -o platform35.zip
echo "0988cacad01b38a18a47bac14a0695f246bc76c1b06c0eeb8eb0dc825ab0c8e0  platform35.zip" | sha256sum -c -
unzip -j platform35.zip '*/android.jar' -d .
curl -fL --retry 3 https://dl.google.com/android/repository/platform-34-ext7_r03.zip -o platform34.zip
echo "1f2e9478d6a7601425ceaa553311dc43191f103d  platform34.zip" | sha1sum -c -
unzip -p platform34.zip '*/android.jar' > android34.jar
```
Save the Qualcomm ZIP to /sdcard/Download/v2.50.40.260831.zip and verify SHA-256. The Android SDK is in HOME, not system directories. Read individual scripts for their exact assumptions. Use owner-controlled storage and a dedicated diagnostic signing key; historical probe key password is a local test-only value, not a credential for any production signing identity. No network/storage Android permissions in the probe.

## Run order
Copy the six probe scripts into Downloads or execute a local repository copy.
```sh
bash /sdcard/Download/asterion_phone_probe.sh 60
bash /sdcard/Download/asterion_cooperative_probe_v2.sh 60
```
Do not normally run cooperative V1; it is retained as a known driver compilation failure. For the original HTP probe, use the historical tested packaging correction:
```sh
sed 's|aapt2 link -I "$ANDROID_JAR"|aapt2 link -I "$HOME/asterion-probe-sdk/android34.jar"|' \
 /sdcard/Download/asterion_npu_probe_build.sh > "$HOME/asterion_npu_probe_build_v2.sh"
bash "$HOME/asterion_npu_probe_build_v2.sh"
```
Install the resulting independent asterion_npu_probe.apk using the normal Android installation UI. Launch Asterion NPU Probe, run HTP qualification, copy report. For the updated sustained APK, run:
```sh
bash /sdcard/Download/asterion_npu_sustained_build.sh
```
Install asterion_npu_sustained_probe.apk as an update to the diagnostic package org.asterion.diagnostics.htpv81, not Nexus. Use the same diagnostic key. Run its 90-second test independently first, then split-screen with Termux:
```sh
bash /sdcard/Download/asterion_gpu_overlap_probe.sh 120
```
Start the APK 90-second run immediately when GPU_SUSTAINED_BEGIN appears. Check actual intersection of HTP/GPU timestamps. Preserve output and numerical checks. Do not infer concurrent performance from separate runs. Stop if device thermal pressure, battery or OS condition warrants it. The diagnostic only lasted seconds/minutes, not an overnight load.

## Known unsuccessful approaches
- NNAPI exposed nnapi-reference CPU only; INT8/UINT8 earlier reference tests failed error 4. Do not treat it as NPU proof.
- Qualcomm qnn-platform-validator executed in Termux: hardware Supported, libraries Not Found, unit test Failed (255), despite physically present FastRPC libraries. The properly packaged app solved the observed access issue.
- Cooperative shader V1 dynamic layouts: Vulkan -13 pipeline compilation failure. V2 static layouts: all three pipelines status0, numerical checks passed.
- API35 resource linking with AAPT2 2.19: failed include path. API34 resource linking worked; do not lower target SDK to bypass native-library declarations.
- Warnings in QNN logs about unsupported VTCM settings, fallback from GPE serialization to hexagon_nn serialization, tiling defaults, HTP extension inference buffers and CFB callbacks were nonfatal in these exact tests; preserve them as diagnostic limitations, not a claim of CPU fallback or universal operator coverage.

## Public documentation
Android uses-native-library: https://developer.android.com/guide/topics/manifest/uses-native-library-element ; Vulkan cooperative matrices: https://registry.khronos.org/vulkan/specs/latest/man/html/vkGetPhysicalDeviceCooperativeMatrixPropertiesKHR.html ; Qualcomm AI Runtime: https://www.qualcomm.com/developer/software/qualcomm-ai-runtime-sdk .
