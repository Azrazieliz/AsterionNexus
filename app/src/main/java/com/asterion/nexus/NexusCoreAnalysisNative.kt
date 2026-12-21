package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.asterion.runtime.NativePackage
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/**
 * Runs only Core's named, admitted file-owned operation through the actual
 * shared native runtime. It is intentionally not an Embedded Library client:
 * the program gets one verified temporary original, not a browsing port.
 */
internal object NexusCoreAnalysisNative {
    private val p = NexusCorpusProtocol
    private val protocol = NexusCoreAnalysisContract

    fun verify(context: Context, packageFile: File, grant: NexusCoreAnalysisContract.Grant,
               signal: CancellationSignal, current: () -> Unit): NexusCoreAnalysisContract.Pin =
        open(context, packageFile, grant, signal, current) { grant.pin }

    fun analyse(context: Context, packageFile: File, grant: NexusCoreAnalysisContract.Grant,
                originalFile: File, original: NexusCoreAnalysisContract.Original,
                signal: CancellationSignal, current: () -> Unit): NexusCoreAnalysisContract.Result {
        val selected = exactOriginalFile(context.cacheDir, originalFile, original.bytes)
        return open(context, packageFile, grant, signal, current) { native ->
            fun checkLive() { signal.throwIfCanceled(); current() }
            checkLive()
            val imported = JSONObject(native.request(protocol.requestImport(original, selected.path, grant).toString()))
            // Invocation inputs contain only the exact short-lived native
            // original lease. No Android path, content URI, account or trust
            // options can reach the file-owned program.
            checkLive()
            val q = protocol.invoke(grant.pin, original, imported)
            val result = protocol.validated(grant.pin, original, imported, JSONObject(native.request(q.toString())))
            checkLive()
            result
        }
        // Closing the native handle ends the owned temporary clip and its
        // directory even if the request was cancelled or failed validation.
        // The Core staging owner, not the native adapter, cleans its copy.
    }

    /** Android may expose its own cache through a parent-directory alias.
     * Permit only that one known staged-original location, not a redirected
     * staging directory or a symlink chosen in place of the exact file. */
    internal fun exactOriginalFile(cacheDir: File, originalFile: File, bytes: Long): File {
        val candidate = originalFile.absoluteFile
        val canonical = candidate.canonicalFile
        if (candidate != canonical) {
            val staging = File(cacheDir.absoluteFile, "remote_ai")
            val resolvedStaging = File(cacheDir.canonicalFile, "remote_ai")
            require(candidate.parentFile == staging && canonical.parentFile == resolvedStaging &&
                candidate.name == canonical.name)
        }
        require(bytes > 0 && Files.isRegularFile(candidate.toPath(), LinkOption.NOFOLLOW_LINKS) &&
            canonical.length() == bytes)
        return canonical
    }

    private fun <T> open(context: Context, packageFile: File, grant: NexusCoreAnalysisContract.Grant,
                         signal: CancellationSignal, current: () -> Unit, block: (NativePackage) -> T): T {
        require(packageFile.absoluteFile == packageFile.canonicalFile && packageFile.isFile &&
            packageFile.length() == grant.pin.packageBytes)
        fun checkLive() { signal.throwIfCanceled(); current() }
        checkLive()
        NexusNativeHost.initialize(context)
        val options = p.copy(grant.opening.trust).put("compute", true).put("edit", false)
            .put("revision", grant.pin.revision).put("preservedBaselineSha256", grant.pin.packageSha)
        NexusNativeHost.configureTrustedCompute(context, options, grant.opening)
        checkLive()
        return NativePackage(packageFile, options.toString()).use { native ->
            signal.setOnCancelListener(native::cancel)
            try {
                checkLive()
                // Complete package SHA, manifest signature and exact native
                // revision are independently verified by the native opener.
                val cap = JSONObject(native.request("{\"method\":\"capabilities\"}"))
                val manifest = JSONObject(native.request(protocol.manifestRequest(grant.pin).toString()))
                protocol.verifyManifest(grant, cap, manifest)
                checkLive()
                block(native).also { checkLive() }
            } finally { signal.setOnCancelListener(null) }
        }
    }
}
