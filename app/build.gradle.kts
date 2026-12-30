import java.security.MessageDigest
import java.util.zip.ZipFile

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Original v0.6.1 signing key: external/secret only, never committed to Git.
// Only the dedicated signed-update workflow sets these environment variables.
val originalKeyStorePath = System.getenv("KUROHA_ORIGINAL_KEYSTORE")
val originalStorePassword = System.getenv("KUROHA_STORE_PASSWORD")
val originalKeyAlias = System.getenv("KUROHA_KEY_ALIAS")
val originalKeyPassword = System.getenv("KUROHA_KEY_PASSWORD")
val hasOriginalSigningKey = listOf(
    originalKeyStorePath, originalStorePassword, originalKeyAlias, originalKeyPassword
).all { !it.isNullOrBlank() }
 
// A single preview signature is required across upgrades. CI's automatically
// generated per-run debug key must never be published as an update APK.
val previewKeyStorePath = System.getenv("ASTERION_PREVIEW_KEYSTORE")
val previewStorePassword = System.getenv("ASTERION_PREVIEW_STORE_PASSWORD")
val previewKeyAlias = System.getenv("ASTERION_PREVIEW_KEY_ALIAS")
val previewKeyPassword = System.getenv("ASTERION_PREVIEW_KEY_PASSWORD")
val hasStablePreviewKey = listOf(
    previewKeyStorePath, previewStorePassword, previewKeyAlias, previewKeyPassword
).all { !it.isNullOrBlank() }

// Match the existing shared runtime profile; do not package a partial
// x86_64 application when the selected local runtime is ARM64 only.
val nativeRuntimeHost = providers.environmentVariable("ASTERION_ANDROID_HOST").orNull
    ?.takeIf { it.isNotBlank() } ?: if (
    System.getProperty("os.arch") in listOf("aarch64", "arm64") &&
    !System.getenv("PREFIX").isNullOrBlank() &&
    file("/system/bin").isDirectory
) "phone" else "ndk"
require(nativeRuntimeHost in setOf("phone", "ndk")) { "Unsupported Asterion native runtime host" }
// A genuine prebuilt runtime may be moved privately between authorized
// build directories. Preserve the existing phone profile by default; an
// explicit NDK reuse also requires independent AAR and receipt digest pins.
// Both routes validate the full source, ABI, platform and component closure.
val preparedNativeRuntime = providers.environmentVariable("ASTERION_PREPARED_RUNTIME_DIR").orNull
    ?.takeIf { it.isNotBlank() }?.let { file(it) }
val preparedRuntimeProfile = providers.environmentVariable("ASTERION_PREPARED_RUNTIME_PROFILE")
    .orNull?.takeIf { it.isNotBlank() } ?: "phone"
require(preparedRuntimeProfile in setOf("phone", "ndk", "ndk-arm64")) { "Unsupported prepared runtime profile" }
val runtimeAbiProfile = providers.environmentVariable("ASTERION_RUNTIME_ABI_PROFILE").orNull?.takeIf { it.isNotBlank() } ?: "default"
require(runtimeAbiProfile in setOf("default", "arm64", "dual") && (nativeRuntimeHost != "phone" || runtimeAbiProfile != "dual")) { "Unsupported runtime ABI profile" }
val nativeRuntimeProfile = if (preparedNativeRuntime != null) preparedRuntimeProfile else if (nativeRuntimeHost == "ndk" && runtimeAbiProfile == "arm64") "ndk-arm64" else nativeRuntimeHost
require(preparedNativeRuntime == null || preparedRuntimeProfile !in setOf("ndk", "ndk-arm64") || nativeRuntimeHost == "ndk") {
    "An NDK handoff must be admitted by an NDK packaging host"
}

// An explicitly selected source-verification invocation compiles the
// actual pinned upstream Java API, without licensing, building or packaging
// native binaries. It is not a replacement runtime or an installable variant.
val sourceVerification = providers.gradleProperty("nexusSourceVerification").orNull == "true"
if (sourceVerification) {
    val allowed = setOf(":app:compileDebugKotlin", ":app:compileDebugJavaWithJavac",
        ":app:testDebugUnitTest", ":fusion:testDebugUnitTest", ":rounder:compileDebugJavaWithJavac", ":rounder:testDebugUnitTest",
        ":app:verifyFrozenVideoProviders", ":app:verifyFrozenVideoProviderSourceCandidate",
        ":creation:test", ":sound-core:test", ":writer-core:test", ":foundry-core:test")
    require(gradle.startParameter.taskNames.isNotEmpty() &&
        gradle.startParameter.taskNames.all { it in allowed }) {
        "Source verification can only compile debug sources and run local JVM regressions; no APK packaging"
    }
    require(preparedNativeRuntime == null) { "Source verification must not admit a runtime artifact" }
}

android {
    namespace = "com.azrael.pixivdumpsync"
    compileSdk = 36
    ndkVersion = "26.3.11579264"
    if (!sourceVerification) externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt") } }
    // Android Gradle Plugin instruments only debug by default.
    // Run transfer simulation against the isolated PhoneTest target instead.
    testBuildType = "phonepilot"

    defaultConfig {
        applicationId = "com.asterion.nexus"
        if (nativeRuntimeProfile in setOf("phone", "ndk-arm64")) ndk { abiFilters += "arm64-v8a" }
        if (!sourceVerification) externalNativeBuild { cmake { targets += listOf("asterioncwd", "nexus_first_files", "nexus_sentencepiece").filter { it != "nexus_sentencepiece" || file("src/main/cpp/third_party/sentencepiece/CMakeLists.txt").isFile } } }
        minSdk = 30
        targetSdk = 35
        versionCode = 10022
        versionName = "0.1.21"
        val revision = providers.environmentVariable("GITHUB_SHA").orNull
        resValue("string", "nexus_source_revision", revision?.takeIf { it.matches(Regex("[0-9a-f]{40}")) } ?: "unknown")

        testInstrumentationRunner = "com.azrael.pixivdumpsync.DeviceTransferSimulation"
    }

    signingConfigs {
        if (hasStablePreviewKey) {
            create("stablePreviewKey") {
                storeFile = file(requireNotNull(previewKeyStorePath))
                storePassword = requireNotNull(previewStorePassword)
                keyAlias = requireNotNull(previewKeyAlias)
                keyPassword = requireNotNull(previewKeyPassword)
                enableV2Signing = true
            }
        }
        if (hasOriginalSigningKey) {
            create("originalUpgradeKey") {
                storeFile = file(requireNotNull(originalKeyStorePath))
                storePassword = requireNotNull(originalStorePassword)
                keyAlias = requireNotNull(originalKeyAlias)
                keyPassword = requireNotNull(originalKeyPassword)
                enableV2Signing = true
            }
        }
    }

    buildTypes {
        create("preview") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".nocturne"
            versionNameSuffix = "-preview"
            isDebuggable = true
            if (hasStablePreviewKey)
                signingConfig = signingConfigs.getByName("stablePreviewKey")
            // Local Windows PC debug signing is persistent when no configured
            // preview signer exists. CI must fail closed on missing key.
            matchingFallbacks += listOf("debug")
        }
        // One-time functional acceptance app before the Downloader–Rounder merge.
        // Separate package identity avoids uninstalling or replacing the owner's
        // differently signed Downloader. Never claim this is an in-place update.
        create("pilot") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".pilotagents"
            versionNameSuffix = "-pilot"
            isDebuggable = true
            matchingFallbacks += listOf("debug")
        }
        // One-off, isolated tester: a different package than the already
        // installed Agents and Acceptance apps. No uninstall/data loss.
        // Its debug signer is CI ephemeral; never offer it as an upgrade.
        create("phonepilot") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".testphone1111"
            versionNameSuffix = "-phone-test"
            isDebuggable = true
            matchingFallbacks += listOf("debug")
        }
        // One isolated post-repair test installation. Existing Acceptance
        // and earlier PhoneTest packages are left untouched because CI's
        // debug certificate cannot update their independently signed APKs.
        create("fieldpilot") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".testphone1113"
            versionNameSuffix = "-field-test"
            isDebuggable = true
            matchingFallbacks += listOf("debug")
        }
        // Final provider-repair trial uses a fresh, isolated package because
        // the owner's .testphone1114 is already installed with a DIFFERENT
        // CI-ephemeral signing certificate. Never erase that app or its data.
        // Production acceptance updates must instead use one retained signer.
        create("providerpilot") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".testphone1115"
            versionNameSuffix = "-provider-test"
            isDebuggable = true
            matchingFallbacks += listOf("debug")
        }
        // Install once alongside previous differently-signed pilots; all
        // future acceptance updates use this exact package and the retained
        // Windows signer. GitHub CI never publishes self-signed updates.
        create("acceptance") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".acceptance"
            versionNameSuffix = "-acceptance"
            // Owner-signed distribution is a release update, never a
            // debug APK. Keep installed package ID and retained signer.
            isDebuggable = false
            // Stable Windows-owned signer allows REAL in-place updates.
            // CI's per-run debug key must never be published for this package.
            signingConfig = if (hasStablePreviewKey)
                signingConfigs.getByName("stablePreviewKey") else null
            matchingFallbacks += listOf("debug")
        }
        release {
            isMinifyEnabled = false
            proguardFiles("creator-reflection.pro")
            // Nexus must never ship with the original Downloader signing certificate.
            // A stable, private Nexus signer is supplied only by the owner's release pipeline.
        }
    }

    buildFeatures { compose = true }
    packaging {
        jniLibs {
            useLegacyPackaging = true
            // The upstream build already qualifies/strips its runtime bytes.
            // AGP must not silently change the recorded ELF payload.
            keepDebugSymbols += setOf("**/libasterion_store.so", "**/libasterion_accel.so",
                "**/libQnn*.so", "**/libc++_shared.so")
        }
    }
    // These are already bundled binary models or archives; avoid duplicate deflation and its large heap allocations.
    androidResources { noCompress += listOf("zip", "onnx", "spm", "whl") }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    jvmToolchain(21)
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

val asterionSdk = layout.buildDirectory.dir("asterion-sdk")
val buildAsterionSdk by tasks.registering(Exec::class) {
    val root = rootProject.layout.projectDirectory
    val script = root.file("scripts/build_asterion_runtime.sh")
    inputs.file(script)
    val verifier = root.file("scripts/admit_asterion_runtime.py")
    inputs.file(verifier)
    inputs.property("runtimeRevision", providers.exec {
        workingDir(root.asFile)
        commandLine("git", "rev-parse", "HEAD:vendor/asterion-format")
    }.standardOutput.asText.map { it.trim() })
    // The committed Files subtree and actual installed accelerator/toolchain
    // selections are part of the artifact identity.
    inputs.property("selectedNativeRuntimeHost", nativeRuntimeHost)
    inputs.property("selectedNativeRuntimeProfile", nativeRuntimeProfile)
    environment("ASTERION_ANDROID_HOST", nativeRuntimeHost)
    for (name in listOf("ANDROID_HOME","ANDROID_SDK_ROOT","NEXUS_ANDROID_NDK_HOME","ANDROID_NDK_HOME",
            "ANDROID_NDK_HOST","JAVA_HOME","PREFIX","QNN_SDK_ROOT","QNN_ANDROID_LIB_DIR","QNN_DSP_LIB_DIR",
            "QNN_SDK_ARCHIVE","ASTERION_QAIRT_LOCAL_LICENSE_ACK","ASTERION_ANDROID_API",
            "ASTERION_COOPERATIVE_SHADERS","ASTERION_PHONE_QUALIFICATION_FIXTURES","GLSLC","ASTERION_GLSLANG",
            "ASTERION_PYTHON","ASTERION_EXPECTED_SOURCE_REVISION","ASTERION_VULKAN_HEADERS","CARGO_HOME","RUSTUP_HOME","RUSTUP_TOOLCHAIN","RUSTFLAGS",
            "VCToolsInstallDir","VCTOOLSINSTALLDIR",
            "ASTERION_RUNTIME_ABI_PROFILE","ASTERION_PREPARED_RUNTIME_PROFILE","ASTERION_PREPARED_RUNTIME_AAR_SHA256","ASTERION_PREPARED_RUNTIME_RECEIPT_SHA256")) {
        inputs.property(name, providers.environmentVariable(name).orElse(""))
    }
    for (name in listOf("QNN_SDK_ROOT","QNN_ANDROID_LIB_DIR","QNN_DSP_LIB_DIR")) {
        providers.environmentVariable(name).orNull?.takeIf { it.isNotBlank() }?.let {
            inputs.files(fileTree(it) { include("**/*.so","**/*.h","**/*.hpp") })
        }
    }
    providers.environmentVariable("ASTERION_VULKAN_HEADERS").orNull?.takeIf { it.isNotBlank() }?.let {
        inputs.files(fileTree(it) { include("vulkan/**/*.h", "vk_video/**/*.h") })
    }
    if (preparedNativeRuntime == null && nativeRuntimeHost == "phone") {
        val archive = file(providers.environmentVariable("QNN_SDK_ARCHIVE")
            .orElse("/sdcard/Download/v2.50.40.260831.zip").get())
        inputs.file(archive)
    }
    outputs.file(asterionSdk.map { it.file("asterion-runtime.aar") })
    outputs.file(asterionSdk.map { it.file("native-build-receipt.json") })
    outputs.file(asterionSdk.map { it.file("asterion-runtime.aar.sha256") })
    outputs.file(asterionSdk.map { it.file("nexus-runtime-source.json") })
    if (preparedNativeRuntime != null) {
        inputs.files(listOf("asterion-runtime.aar", "asterion-runtime.aar.sha256",
            "native-build-receipt.json", "nexus-runtime-source.json").map { preparedNativeRuntime.resolve(it) })
        // Recheck the installed platform and committed Files subtree even when a
        // previous identical AAR has already been copied into app/build.
        outputs.upToDateWhen { false }
        environment("ASTERION_PREPARED_RUNTIME_PROFILE", preparedRuntimeProfile)
        commandLine(providers.environmentVariable("ASTERION_PYTHON").orElse("python3").get(),
            verifier.asFile, "admit", root.asFile, preparedNativeRuntime, asterionSdk.get().asFile)
    } else {
        commandLine("bash", script.asFile, asterionSdk.get().asFile)
    }
}

// Even an up-to-date local AAR must match the current checkout, linked
// production receipt and installed platform. Do not rebuild just to verify.
val verifyAsterionSdk by tasks.registering(Exec::class) {
    dependsOn(buildAsterionSdk)
    val root = rootProject.layout.projectDirectory
    commandLine(providers.environmentVariable("ASTERION_PYTHON").orElse("python3").get(),
        root.file("scripts/admit_asterion_runtime.py").asFile, "verify", root.asFile,
        asterionSdk.get().asFile, nativeRuntimeProfile)
}

val sourceVerificationJar = layout.buildDirectory.file("asterion-source-verification/runtime-java-only.jar")
val compileAsterionSourceVerification by tasks.registering(Exec::class) {
    val root = rootProject.layout.projectDirectory
    val script = root.file("scripts/compile_asterion_source_verification.sh")
    inputs.file(script)
    inputs.file(root.file("scripts/admit_asterion_runtime.py"))
    inputs.property("expectedFilesRevision", providers.environmentVariable("ASTERION_EXPECTED_SOURCE_REVISION").orElse(""))
    inputs.dir(root.dir("vendor/asterion-format/native/android/src"))
    inputs.property("runtimeRevision", providers.exec {
        workingDir(root.asFile)
        commandLine("git", "rev-parse", "HEAD:vendor/asterion-format")
    }.standardOutput.asText.map { it.trim() })
    outputs.file(sourceVerificationJar)
    commandLine("bash", script.asFile, sourceVerificationJar.get().asFile)
}
if (sourceVerification) gradle.taskGraph.whenReady {
    check(allTasks.none { task ->
        task.path in setOf(":app:buildAsterionSdk", ":app:verifyAsterionSdk") ||
            (task.project == project && task.name.matches(Regex("^(assemble|bundle|install|package|sign)(Debug|Release|Preview|Pilot|Phonepilot|Fieldpilot|Providerpilot|Acceptance)$")))
    }) { "Source-only verification must never produce an APK or consume a native runtime build" }
}

dependencies {
    if (sourceVerification) {
        compileOnly(files(sourceVerificationJar).builtBy(compileAsterionSourceVerification))
        testImplementation(files(sourceVerificationJar).builtBy(compileAsterionSourceVerification))
    } else {
        implementation(files(asterionSdk.map { it.file("asterion-runtime.aar") }).builtBy(verifyAsterionSdk))
    }
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("com.google.android.filament:filament-utils-android:1.56.0")
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-transformer:1.11.1")
    implementation("androidx.media3:media3-effect:1.11.1")
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.compose.ui:ui:1.7.6")
    implementation("androidx.compose.foundation:foundation:1.7.6")
    implementation("androidx.compose.material3:material3:1.3.1")
    implementation("androidx.compose.ui:ui-tooling-preview:1.7.6")
    implementation(project(":fusion"))
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.28.0")
    implementation(project(":rounder"))
    implementation(project(":creation"))
    implementation(project(":sound-core"))
    implementation(project(":writer-core"))
    implementation(project(":foundry-core"))
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
    implementation("org.jsoup:jsoup:1.18.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("org.libtorrent4j:libtorrent4j:2.1.0-39")
    runtimeOnly("org.libtorrent4j:libtorrent4j-android-arm64:2.1.0-39")
    runtimeOnly("org.libtorrent4j:libtorrent4j-android-arm:2.1.0-39")
    runtimeOnly("org.libtorrent4j:libtorrent4j-android-x86_64:2.1.0-39")
    implementation("net.lingala.zip4j:zip4j:2.11.5")
    implementation("com.github.junrar:junrar:8.1.1")
    // Native RAR5 decoder. 1.1.6 is built against SDK 36, matching Nexus.
    implementation("me.zhanghai.android.libarchive:library:1.1.6")
    // Structural PDF editing: preserve original content streams, not raster copies.
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    implementation("dev.ffmpegkit-maintained:yt-dlp-android:2.0.2")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}


/** Fail closed before producing the ONE remaining acceptance APK.
 * Earlier APKs omitted the wheel declared in VideoExtractorVersion, and
 * silently ran the old unsupported extractor despite passing unit tests.
 * The exact wheel is published by PyPI with an independently checked SHA.
 */
val verifyBundledYtDlp by tasks.registering {
    doLast {
        val wheel = file("src/main/assets/yt_dlp-2026.10.26-py3-none-any.whl")
        check(wheel.isFile) {
            "Required yt-dlp 2026.10.26 wheel is missing. Do not build " +
                "another acceptance APK without the actual pinned binary asset."
        }
        val digest = MessageDigest.getInstance("SHA-256")
        wheel.inputStream().buffered().use { stream ->
            val buffer = ByteArray(131_072)
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        check(actual == "a05c5b5d8562f7e8a62f5334348b406af4930d56d3a65f8021d14af0e22339ae") {
            "Bundled yt-dlp wheel has an unexpected checksum: refusing acceptance APK"
        }
    }
}

// Every Nexus installable build must include the exact original extractor wheel.
tasks.matching { it.name.startsWith("package") && (it.name.endsWith("Debug") || it.name.endsWith("Preview") || it.name.endsWith("Release")) }
    .configureEach { dependsOn(verifyBundledYtDlp) }

// Do not affect ordinary source-only tests; protect actual APK packaging.
tasks.matching {
    it.name == "packageAcceptance" || it.name == "mergeAcceptanceAssets"
}.configureEach {
    dependsOn(verifyBundledYtDlp)
}


/**
 * Owner-reported v1.3.72 working video providers are frozen until independently
 * retested on Android. The seven failing providers are NOT frozen. This fast
 * source-identity gate runs on every Acceptance APK package, even when a build
 * is requested without running the broader JVM unit-test suite.
 * Full behavioral fixtures remain in WorkingVideoProviderFreezeTest.
 */
// Physical acceptance hashes remain unchanged. The source-only candidate
// recognizes exactly the two C75 transport-injection blobs, not an accepted
// provider release. Any unrelated byte drift still fails both checks.
val acceptedVideoProviderBlobs = linkedMapOf(
        "BubblecumSelectedOriginalSource.kt" to "65af6f3b99abeace2b25c62836c882898a405e26",
        "JavGuruOriginalSource.kt" to "be1940889517f07356299b04d77d4d545336984a",
        "JavGuruJkNativeHls.kt" to "dea17996493751e259a196f7019d0656717ac2f4",
        "PornhubOriginalSource.kt" to "c8387035b387c8b9b1b97b00458b27c7a33a0f9d",
        "ArchivebateSelectedMedia.kt" to "7380651fe85ba193c6de3ca891622291a7cca6d8",
        "RoshyPackedOriginalSource.kt" to "a63a72b58f0ed1c3d0c78790e9e9f5b49dab8e83",
        "FullPornerOriginalSource.kt" to "312878511c2b3fbb2be47e571d6cba5de8fbcd67",
        "FullPornerParallelOriginal.kt" to "598c7392829a599093b0bd20b1a46ed63051446b",
        "ThreeDHentaiSignedOriginal.kt" to "9bff43bbdf5d29479e4ac41636b21a2c3b159fa7",
        "Rule34VideoOriginalSource.kt" to "02d00276a554a92c685eef249656f9bcaf3e846f",
        "EpornerOriginalSource.kt" to "c9c4b21720bfbd702d48dea5be6a11dab38bc485",
        "FreePornVideosOriginalSource.kt" to "184e349e1b97800746578f79aa2bc1c9250fdeaa",
        "TaiAvOriginalSource.kt" to "aef7612803d49acef9027d99faa95421450b2488",
        "WatchPornOriginalSource.kt" to "f0376ab8528479b93b7173b33a46b345c7c20913"
)
val pendingTransportOnlyProviderBlobs = mapOf(
        "JavGuruJkNativeHls.kt" to "ead2594911ca9ee1e59e61dcc24e831d0455a066",
        "FullPornerParallelOriginal.kt" to "42dab6d7ccb60c1b901708a2a8202e71427677e0"
)
fun verifyProviderSourceBlobs(sourceCandidate: Boolean) {
    check(acceptedVideoProviderBlobs.size == 14)
    check(pendingTransportOnlyProviderBlobs.keys.all { it in acceptedVideoProviderBlobs })
    for ((filename, acceptedSha) in acceptedVideoProviderBlobs) {
        val source = file("src/main/java/com/asterion/videoflow/$filename")
        check(source.isFile) { "Frozen video engine source missing: $filename" }
        val bytes = source.readText(Charsets.UTF_8)
            .replace("\r\n", "\n").toByteArray(Charsets.UTF_8)
        val md = MessageDigest.getInstance("SHA-1")
        md.update(("blob " + bytes.size + "\u0000").toByteArray(Charsets.US_ASCII))
        md.update(bytes)
        val actual = md.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        val expected = if (sourceCandidate) pendingTransportOnlyProviderBlobs[filename] ?: acceptedSha else acceptedSha
        check(actual == expected) {
            "FROZEN WORKING PROVIDER CHANGED: $filename. " +
                if (sourceCandidate) "Unexpected source drift beyond the exact C75 transport candidate."
                else "Revalidate real original/thumbnail delivery before updating its baseline."
        }
        if (sourceCandidate && filename in pendingTransportOnlyProviderBlobs)
            logger.lifecycle("SOURCE CANDIDATE ONLY: $filename; physical provider acceptance remains pending")
    }
}
val verifyFrozenVideoProviders by tasks.registering {
    group = "verification"
    description = "Require the physically accepted working-provider source baselines"
    doLast { verifyProviderSourceBlobs(false) }
}
val verifyFrozenVideoProviderSourceCandidate by tasks.registering {
    group = "verification"
    description = "Verify exact source candidate without claiming physical provider acceptance"
    doLast {
        check(sourceVerification) { "Candidate-only gate requires explicit source verification" }
        verifyProviderSourceBlobs(true)
    }
}
tasks.matching { it.name == "packageAcceptance" }.configureEach {
    // Shared selected-media and poster adapters (Hentaibros, Rule34Video,
    // Archivebate catalog) are also covered by behavioral JVM fixtures.
    // No future Acceptance APK may bypass those checks.
    dependsOn(verifyFrozenVideoProviders)
    dependsOn("testAcceptanceUnitTest")
}

/** JVM loopback-original tests write several MiB of genuinely received
 * range bytes. Windows' user TEMP (normally on C:) may have insufficient
 * headroom while Android dex/signing builds run concurrently on D:.
 * Keep test scratch in the same build volume. This does NOT change the
 * Android app, any frozen provider, its 64MiB production reserve or tests'
 * length/hash/ETag/original-integrity assertions.
 */
tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    systemProperty("nexus.sourceVerification", sourceVerification.toString())
    // Windows' final acceptance gate previously crashed HotSpot with native
    // allocation failures (hs_err_pid19812/22472), not failed JUnit cases.
    // Isolate test class batches and avoid many concurrent GC/worker threads
    // while keeping every existing acceptance assertion in force.
    if (System.getProperty("os.name").contains("Windows", ignoreCase=true)) {
        maxParallelForks=1
        forkEvery=40
        maxHeapSize="512m"
        jvmArgs("-XX:+UseSerialGC")
    }
    val scratch=project.layout.buildDirectory
        .dir("test-scratch/${name}").get().asFile
    systemProperty("java.io.tmpdir",scratch.absolutePath)
    doFirst {
        check(scratch.isDirectory || scratch.mkdirs()) {
            "Cannot create durable JVM acceptance-test scratch directory"
        }
    }
}

/** A signed production candidate must carry the genuine Core model package.
 * Debug source checks may run without fetching large model weights. */
val requireCoreReleaseModel = tasks.register("requireCoreReleaseModel") {
    val bundle = rootProject.file("fusion/src/main/assets/bundled_wd_vit_v3.zip")
    inputs.file(bundle).optional()
    doLast {
        require(bundle.isFile && bundle.length() > 10_000_000L) {
            "Core model missing: run scripts/prepare_bundled_wd_vit_v3.py and its inference test"
        }
        ZipFile(bundle).use { zip ->
            val model = zip.getEntry("model.onnx")
            val metadata = zip.getEntry("metadata.json")
            require(model != null && model.size > 10_000_000L && metadata != null) {
                "Invalid inherited Core model bundle"
            }
            val digest = MessageDigest.getInstance("SHA-256")
            zip.getInputStream(model).use { input ->
                val buffer = ByteArray(1024 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            val sha = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
            val descriptor = zip.getInputStream(metadata).bufferedReader().use { it.readText() }
            require(descriptor.contains("\"model_id\":\"asterion-wd-vit-tagger-v3\"") &&
                descriptor.contains("\"upstream_model_sha256\":\"35f23693620b668f4d53fd3c62bf65e40af739bc52c7eb0fbc49258b58d065b6\"") &&
                descriptor.contains("\"packaged_model_sha256\":\"$sha\"") &&
                descriptor.contains("fusion_wd_features")) {
                "Core model descriptor or graph checksum mismatch"
            }
        }
    }
}
tasks.matching { it.name == "preReleaseBuild" }.configureEach { dependsOn(requireCoreReleaseModel) }

/** Production release requires the actual offline reading model, not an empty
 * app claiming OCR capability. Debug/source builds remain independent. */
val requireBookOcrReleaseModel = tasks.register("requireBookOcrReleaseModel") {
    val bundle = rootProject.file("fusion/src/main/assets/bundled_ppocrv5_cjk.zip")
    inputs.file(bundle).optional()
    doLast {
        require(bundle.isFile && bundle.length() > 1_000_000L) {
            "Verified PP-OCRv5 model missing: run scripts/prepare_nexus_ocr.py"
        }
        ZipFile(bundle).use { zip ->
            val meta = zip.getEntry("metadata.json")
            require(meta != null && meta.size in 1..100_000)
            val descriptor = zip.getInputStream(meta).bufferedReader().use { it.readText() }
            require(descriptor.contains("asterion-ppocrv5-cjk") &&
                descriptor.contains("3b76726c3606c4af92f5133b359ed14e0d30a455") &&
                descriptor.contains("reference_smoke") && descriptor.contains("artifact_sha256"))
            for (name in listOf("det.onnx","rec.onnx","dict.txt")) {
                val entry = zip.getEntry(name)
                require(entry != null && entry.size in 1..100_000_000)
                val md = MessageDigest.getInstance("SHA-256")
                zip.getInputStream(entry).use { input ->
                    val b = ByteArray(131072)
                    while (true) { val n = input.read(b); if (n < 0) break; if(n>0)md.update(b,0,n) }
                }
                val digest = md.digest().joinToString("") { "%02x".format(it) }
                require(descriptor.contains("\"$name\": \"$digest\"")) { "OCR artifact hash mismatch: $name" }
            }
        }
    }
}
tasks.matching { it.name == "preReleaseBuild" }.configureEach { dependsOn(requireBookOcrReleaseModel) }


// Required owner-facing release model assets: both accepted source languages.
// Debug source-only CI remains independent of downloading large weights.
val requireTranslationReleaseModels = tasks.register("requireTranslationReleaseModels") {
    doLast {
        val root = file("src/main/assets/translation-models")
        val revisions = linkedMapOf(
            "ja" to "1a906cfaaf7c8f4193f67f5885c082aa6dbd9d16",
            "ko" to "d9fa1ac6008242100fecb4fff9b0a5917a1be81f",
            "zh" to "9c374f0b7aca709787cea97b047bfbbd1559d177"
        )
        for ((language, revision) in revisions) {
            val model = root.resolve(language)
            val manifest = model.resolve("manifest.json")
            require(manifest.isFile && manifest.length() in 1..100_000) { "Missing validated translation model: $language" }
            val descriptor = manifest.readText()
            require(descriptor.contains(revision) && descriptor.contains("\"reference_smoke_passed\": true")) {
                "Translation model validation missing: $language"
            }
            if(language=="zh")require(descriptor.contains("\"repo\": \"Xenova/m2m100_418M\"")&&
                descriptor.contains("\"decode_policy\": \"beam4-m2m100-v1\"")&&descriptor.contains("\"precision\": \"int8\"")){
                "Required Chinese model provenance missing"
            }
            for (name in listOf("encoder.onnx","decoder.onnx","source.spm","target.spm","vocab.json","config.json")) {
                val asset = model.resolve(name)
                require(asset.isFile && asset.length() > 0) { "Missing translation artifact: $language/$name" }
                val md = MessageDigest.getInstance("SHA-256")
                asset.inputStream().buffered().use { input ->
                    val bytes = ByteArray(131072)
                    while (true) { val n = input.read(bytes); if (n < 0) break; if(n>0)md.update(bytes,0,n) }
                }
                val hash = md.digest().joinToString("") { "%02x".format(it) }
                if(language=="zh")require(hash==mapOf(
                    "encoder.onnx" to "13a94e354a9140764eb81102d77d3ec6952d796e6f113c651eeb3c3443da0386",
                    "decoder.onnx" to "6015e31c8976659aedb06058c4dadf0f400d087a3f9830f838e68f220d79bcb6",
                    "source.spm" to "d8f7c76ed2a5e0822be39f0a4f95a55eb19c78f4593ce609e2edbc2aea4d380a",
                    "target.spm" to "d8f7c76ed2a5e0822be39f0a4f95a55eb19c78f4593ce609e2edbc2aea4d380a",
                    "vocab.json" to "baafe1df0018fd2f821b34532a38ce67e44d38b63c9c671f727fe51479a72993",
                    "config.json" to "a64d6af06e3a433f50c7ea6922d8e5427404a8534445ad2ffc68c577954aa396"
                ).getValue(name)) { "Pinned Chinese artifact differs from independently smoked bytes: $name" }
                require(descriptor.contains("\"$name\": \"$hash\"")) { "Translation artifact hash mismatch: $language/$name" }
            }
        }
        require(file("src/main/cpp/third_party/sentencepiece/CMakeLists.txt").isFile) { "Native translation tokenizer missing" }
    }
}
tasks.matching { it.name == "preReleaseBuild" }.configureEach { dependsOn(requireTranslationReleaseModels) }

/** The original per-subject Core detector must be available offline in release. */
val requireSubjectDetectorReleaseModel = tasks.register("requireSubjectDetectorReleaseModel") {
    val model = rootProject.file("fusion/src/main/assets/bundled_anime_person_v11_n.onnx")
    inputs.file(model).optional()
    doLast {
        require(model.isFile && model.length() == 12_102_560L) {
            "Pinned Core subject detector missing: run scripts/prepare_nexus_subject_detector.py"
        }
        val md = MessageDigest.getInstance("SHA-256")
        model.inputStream().buffered().use { input ->
            val bytes = ByteArray(131072)
            while (true) { val n = input.read(bytes); if (n < 0) break; if(n>0)md.update(bytes,0,n) }
        }
        val actual = md.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        require(actual == "6fcdfc6af18b3a26aca62aad0e00faffbeea23413abf868808d2d98d399999c9") {
            "Subject detector SHA-256 mismatch"
        }
    }
}
tasks.matching { it.name == "preReleaseBuild" }.configureEach { dependsOn(requireSubjectDetectorReleaseModel) }

// Nexus-only Korean OCR package is mandatory; preserve the original Core/CJK models.
val requireKoreanOcrReleaseModel = tasks.register("requireKoreanOcrReleaseModel") {
    val bundle = rootProject.file("fusion/src/main/assets/bundled_ppocrv5_korean.zip")
    inputs.file(bundle).optional()
    doLast {
        require(bundle.isFile && bundle.length() > 1_000_000L) { "Korean OCR weights missing" }
        ZipFile(bundle).use { zip ->
            val meta = zip.getEntry("metadata.json")
            require(meta != null && meta.size in 1..100_000)
            val descriptor = zip.getInputStream(meta).bufferedReader().use { it.readText() }
            require(descriptor.contains("asterion-ppocrv5-korean") &&
                descriptor.contains("3b76726c3606c4af92f5133b359ed14e0d30a455") &&
                descriptor.contains("reference_smoke") && descriptor.contains("artifact_sha256"))
            for (name in listOf("det.onnx","rec.onnx","dict.txt")) {
                val entry = zip.getEntry(name)
                require(entry != null && entry.size in 1..64_000_000)
                val md = MessageDigest.getInstance("SHA-256")
                zip.getInputStream(entry).use { input ->
                    val b = ByteArray(131072)
                    while (true) { val n = input.read(b); if (n < 0) break; if(n>0)md.update(b,0,n) }
                }
                val digest = md.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
                require(descriptor.contains("\"$name\": \"$digest\"")) { "Korean OCR artifact hash mismatch: $name" }
            }
        }
    }
}
tasks.matching { it.name == "preReleaseBuild" }.configureEach { dependsOn(requireKoreanOcrReleaseModel) }

// Independent Nexus video intelligence model, never a Core replacement.
val requireVideoModelRelease = tasks.register("requireVideoModelRelease") {
    val model = file("src/main/assets/video-models/transnetv2.onnx")
    inputs.file(model).optional()
    doLast {
        require(model.isFile && model.length() == 31_254_511L) { "TransNetV2 weights missing" }
        val descriptor = model.resolveSibling("transnetv2.json")
        require(descriptor.isFile && descriptor.readText().contains("\"reference_smoke_passed\": true"))
        val md = MessageDigest.getInstance("SHA-256")
        model.inputStream().buffered().use { input ->
            val bytes = ByteArray(131072)
            while (true) { val n = input.read(bytes); if(n<0)break; if(n>0)md.update(bytes,0,n) }
        }
        require(md.digest().joinToString("") { "%02x".format(it.toInt() and 255) } ==
            "43d4e5c404c8ae06f8cb5a196c13bebf739381d432ddb6bd2d9d3a488e77b436")
        require(model.resolveSibling("LICENSE-TransNetV2.txt").isFile)
    }
}
tasks.matching { it.name == "preReleaseBuild" }.configureEach { dependsOn(requireVideoModelRelease) }
