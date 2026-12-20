package com.asterion.videoflow

import java.io.File

/** Native process working directory for embedded yt-dlp temp-file creation.
 * The library is packaged for each supported Android ABI.
 */
internal object AsterionCwd {
    init { System.loadLibrary("asterioncwd") }
    private external fun cd(path:ByteArray):Int

    @Synchronized fun enter(directory:File) {
        require(directory.isDirectory && directory.canWrite()) {
            "Download staging is not writable"
        }
        // JNI's string accessor returns modified UTF-8, which does not
        // represent non-BMP characters the way the filesystem does.
        val errno=cd(directory.absolutePath.encodeToByteArray(throwOnInvalidSequence=true))
        check(errno==0) {"Cannot change download working directory (errno="+errno+")"}
    }
}
