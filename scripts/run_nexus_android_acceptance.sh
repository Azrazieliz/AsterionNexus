#!/usr/bin/env bash
set -eu
adb wait-for-device
until [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ]; do sleep 2; done
sleep 12
adb install -r app/build/outputs/apk/phonepilot/app-phonepilot.apk
adb install -r app/build/outputs/apk/androidTest/phonepilot/app-phonepilot-androidTest.apk
adb logcat -c
set +e
timeout --signal=TERM --kill-after=10s 600s adb shell am instrument -w -r com.asterion.nexus.testphone1111.test/com.azrael.pixivdumpsync.DeviceTransferSimulation > nexus-android-instrumentation.txt 2>&1; printf '%s\n' "$?" > nexus-android-exit.txt
adb logcat -b crash -d -v threadtime > nexus-android-crashes.txt
adb logcat -d -v threadtime > nexus-android-logcat.txt
# Copy diagnostic frames before Android instrumentation exits. These
# are actual PixelCopy results, never a substitute for pixel checks.
mkdir -p nexus-gltf-evidence
# Android 11 blocks adb shell from another app's Android/data.
# run-as executes as this debuggable CI package's own UID and
# streams only its private 128x128 diagnostic PNGs, not user data.
for image in native-surface.png composited-window.png; do
  if adb exec-out run-as com.asterion.nexus.testphone1111 cat "files/nexus-gltf-evidence/$image" > "nexus-gltf-evidence/$image"; then
    test -s "nexus-gltf-evidence/$image" || rm -f "nexus-gltf-evidence/$image"
  else
    rm -f "nexus-gltf-evidence/$image"
    echo "Nexus diagnostic $image was unavailable through app-scoped run-as"
  fi
done
mkdir -p nexus-workspace-evidence
for image in home.png automation.png review.png; do
  if ! adb exec-out run-as com.asterion.nexus.testphone1111 cat "files/nexus-workspace-evidence/$image" > "nexus-workspace-evidence/$image"; then
    rm -f "nexus-workspace-evidence/$image"
  fi
done
set -e
cat nexus-android-instrumentation.txt
grep -Fx '0' nexus-android-exit.txt
if grep -Fq 'Process crashed' nexus-android-instrumentation.txt; then cat nexus-android-crashes.txt; exit 1; fi
grep -F 'AST_SIM: NATIVE_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: NATIVE_206_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: NEXUS_ACQ_LIB_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: NEXUS_STORAGE_POLICY_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: PARALLEL_NATIVE_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: PYTHON_RUNTIME_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: EMBEDDED_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: DONOR_MIGRATION_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: CORE_LEGACY_RECOVERY_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: DISCOVERY_CATALOGUE_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: ADAPTIVE_PROVIDER_RECIPE_AND_ORIGINAL_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: ASTERION_WIRE_IMPORT_AND_LAZY_HASH_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: ASTERION_INDEXED_PACKAGE_NATIVE_EXECUTION_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: DEVICE_FILENAME_SEARCH_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: EPISODE_ASSEMBLY_ORIGINAL_AND_PROGRESS_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: WORKSPACE_HOME_AUTOMATION_AND_REVIEW_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: NATIVE_INFERENCE_CANCELLATION_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: ARTWORK_STAGING_RECOVERY_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: PIXIV_PUBLICATION_AUTHORIZATION_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: SEARCH_EVIDENCE_AND_ARTIST_PAGING_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: ACQUISITION_RECOVERY_POLICY_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: OPEN_PLATFORM_LEDGER_AUTHORIZATION_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: CONTINUATION_PAGING_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: CATALOGUE_CORE_INTAKE_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: MEDIA_EXPORT_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: NATIVE_READER_MODES_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: ORIGINAL_IMAGE_QUALITY_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: HIGH_QUALITY_PREVIEW_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: BOUNDED_LARGE_PREVIEW_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: PERSISTENT_DERIVED_PREVIEW_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: SCOPED_REGISTRY_PREVIEW_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: X_ACQUISITION_AUTHORIZATION_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: PUBLICATION_LEDGER_ISOLATION_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: NEXUS_IMAGE_GESTURES_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: INTEGRATED_VIEWER_OPACITY_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: PORTRAIT_VIDEO_GRID_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: HOME_CATALOGUE_SCOPE_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: MIXED_ARTWORK_LAYOUT_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: GLTF_RENDER_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: COMIC_LETTERING_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: SERIES_LORE_OK' nexus-android-instrumentation.txt
grep -F 'AST_SIM: PASS' nexus-android-instrumentation.txt
if grep -Fq 'FATAL EXCEPTION' nexus-android-crashes.txt; then cat nexus-android-crashes.txt; exit 1; fi

# A second, distinct process must read the persisted derived pixels without their source.
# This package is exclusively the isolated phonepilot instrumentation target.
adb shell am force-stop com.asterion.nexus.testphone1111
set +e
timeout --signal=TERM --kill-after=10s 120s adb shell am instrument -w -r -e nexus_cache_restart true com.asterion.nexus.testphone1111.test/com.azrael.pixivdumpsync.DeviceTransferSimulation >> nexus-android-instrumentation.txt 2>&1
restart_exit=$?
adb logcat -b crash -d -v threadtime > nexus-android-crashes.txt
adb logcat -d -v threadtime > nexus-android-logcat.txt
set -e
tail -n 25 nexus-android-instrumentation.txt
test "$restart_exit" = 0
grep -F 'AST_SIM: PERSISTENT_PREVIEW_PROCESS_RESTART_OK' nexus-android-instrumentation.txt
if grep -Fq 'FATAL EXCEPTION' nexus-android-crashes.txt; then cat nexus-android-crashes.txt; exit 1; fi

# Independent live qualification uses a published NASA photograph and the
# same adaptive catalog, selected-original transfer, and readback as Nexus.
live_exit=0
timeout --signal=TERM --kill-after=10s 180s adb shell am instrument -w -r \
  -e nexus_live_adaptive true com.asterion.nexus.testphone1111.test/com.azrael.pixivdumpsync.DeviceTransferSimulation \
  > nexus-android-live-adaptive.txt 2>&1 || live_exit=$?
cat nexus-android-live-adaptive.txt
live_gate_exit=0
python3 -B scripts/nexus_live_acquisition_gate.py nexus-android-live-adaptive.txt "$live_exit" \
  > nexus-android-live-adaptive-result.json || live_gate_exit=$?
cat nexus-android-live-adaptive-result.json
exit "$live_gate_exit"
