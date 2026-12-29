package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import java.io.InputStream
import java.io.InterruptedIOException
import java.security.MessageDigest

/** One observed stream, not an anonymous temporary copy of the original.
 * An unversioned SAF selection gains no revision or persistent authority.
 * A Library location must still name the same bytes after the read. */
internal object NexusModelInput {
    data class Mesh(val model: NexusMesh, val sha: String, val bytes: Long)
    private data class Read<T>(val value: T, val digest: String, val size: Long)

    @JvmStatic
    fun openMesh(c: Context, uri: Uri, title: String, mime: String?, signal: CancellationSignal): Mesh {
        val remote = if (uri.authority == FgTeraboxDocumentsProvider.AUTHORITY) {
            val selected = FgTeraboxDocumentsProvider.scopedFile(uri)
            NexusCloudOperations.inspectSelected(c, uri).also { pin ->
                check(selected.size < 0 || selected.size == pin.bytes)
            }
        } else null
        val loaded = read(c, uri, remote?.bytes ?: -1L, remote?.md5.orEmpty(), signal) { input, length ->
            NexusMesh.open(input, title, mime, length)
        }
        if (remote != null) check(NexusCloudOperations.inspectSelected(c, uri) == remote)
        signal.throwIfCanceled()
        return Mesh(loaded.value, loaded.digest, loaded.size)
    }

    data class DirectGlb(val buffer:java.nio.ByteBuffer,val sha:String,val budget:NexusGltfWorkspace.Admission)
    private class NeedsConversion:java.io.IOException()
    /** Try the selected original's GLB header before reading the rest.
     * A native self-contained source is hashed once into its final direct
     * renderer buffer. Linked-resource files fall back before allocating
     * the binary; no full source duplicate is retained. */
    fun directGlb(c:Context,uri:Uri,signal:CancellationSignal?):DirectGlb?{
        val remote=if(uri.authority==FgTeraboxDocumentsProvider.AUTHORITY)
            NexusCloudOperations.inspectSelected(c,uri) else null
        if(remote!=null&&!remote.md5.matches(Regex("[0-9a-f]{32}")))return null
        val budget=NexusGltfWorkspace.direct(c)
        val loaded=try{
            read(c,uri,remote?.bytes?:-1L,remote?.md5.orEmpty(),signal){input,known->
                val stream=java.io.DataInputStream(input)
                val first=ByteArray(4)
                var n=0
                while(n<first.size){val part=stream.read(first,n,first.size-n);if(part<0)throw NeedsConversion();check(part>0);n+=part}
                if(java.nio.ByteBuffer.wrap(first).order(java.nio.ByteOrder.LITTLE_ENDIAN).int!=0x46546c67)throw NeedsConversion()
                val prefix=ByteArray(20)
                System.arraycopy(first,0,prefix,0,4);stream.readFully(prefix,4,16)
                val header=java.nio.ByteBuffer.wrap(prefix).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                header.position(4);val version=header.int;val size=header.int
                val metadata=header.int;val tag=header.int
                require(version==2&&size>=28&&(known<0||known==size.toLong())&&tag==0x4e4f534a&&
                    metadata>0&&metadata%4==0&&metadata<=size-28){"Invalid GLB original extent"}
                require(metadata.toLong()<=budget.metadataBytes){"Insufficient GLB metadata workspace"}
                val json=ByteArray(metadata);stream.readFully(json)
                if(NexusGltfEmbedded.hasExternalReferences(java.nio.ByteBuffer.wrap(json)))throw NeedsConversion()
                require(size.toLong()<=budget.sourceBytes){"Insufficient direct GLB source memory"}
                // No byte[] of full GLB, no copy of embedded binary.
                val result=java.nio.ByteBuffer.allocateDirect(size)
                result.put(prefix);result.put(json)
                val block=ByteArray(128*1024)
                while(result.hasRemaining()){
                    val count=minOf(result.remaining(),block.size)
                    stream.readFully(block,0,count);result.put(block,0,count)
                }
                check(stream.read()==-1){"GLB original extent changed"}
                result.flip();result
            }
        }catch(_:NeedsConversion){return null}
        if(remote!=null)check(NexusCloudOperations.inspectSelected(c,uri)==remote){"Model original changed"}
        signal?.throwIfCanceled()
        return DirectGlb(loaded.value,loaded.digest,budget)
    }

    /** GLB conversion still needs a contiguous input. Prefer an exact-size
     * allocation to the old growing byte buffer followed by a complete copy. */
    fun bytes(c: Context, uri: Uri, limit: Int, expected: Long, md5: String, signal: CancellationSignal?): ByteArray {
        val runtime = Runtime.getRuntime()
        val room = (runtime.maxMemory() - runtime.totalMemory() + runtime.freeMemory()).coerceAtLeast(0L)
        val budget = minOf(limit.toLong(), (room - maxOf(16L shl 20, runtime.maxMemory() / 8)) / 4)
        require(budget > 0L && expected <= budget) { "Insufficient model preview memory" }
        return read(c, uri, expected, md5, signal) { input, length -> contiguous(input, length, budget.toInt()) }.value
    }

    internal fun contiguous(input: InputStream, length: Long, budget: Int): ByteArray {
        require(budget > 0 && length in -1L..budget.toLong() && length != 0L)
        if (length > 0) {
            val bytes = ByteArray(length.toInt())
            var done = 0
            while (done < bytes.size) {
                val n = input.read(bytes, done, bytes.size - done)
                check(n > 0) { "Short model read" }
                done += n
            }
            check(input.read() == -1) { "Model grew during opening" }
            return bytes
        }
        // A pipe may not report its length. Grow by bounded blocks, not
        // geometrically, and never retain a duplicate of each previous prefix.
        val blocks = ArrayList<ByteArray>()
        var total = 0
        while (total < budget) {
            val block = ByteArray(minOf(65536, budget - total))
            var used = 0
            while (used < block.size) {
                val n = input.read(block, used, block.size - used)
                if (n < 0) break
                check(n > 0) { "Incomplete model resource" }
                used += n
            }
            if (used > 0) { blocks.add(block); total += used }
            if (used < block.size) break
        }
        require(total > 0 && input.read() == -1) { "Missing or oversized model resource" }
        val result = ByteArray(total)
        var offset = 0
        for (block in blocks) {
            val count = minOf(block.size, total - offset)
            block.copyInto(result, offset, 0, count)
            offset += count
        }
        return result
    }

    private fun <T> read(c: Context, uri: Uri, expected: Long, md5: String, signal: CancellationSignal?,
                         decoder: (InputStream, Long) -> T): Read<T> {
        fun active() {
            signal?.throwIfCanceled()
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Model opening cancelled")
        }
        active()
        require((uri.scheme == "content" || uri.scheme == "file" && uri.authority.isNullOrEmpty()) && expected >= -1)
        val original = if (NexusArchiveOperation.available(c, uri)) NexusLibraryProvider.selectedOriginal(c, uri) else null
        val prior = NexusDeviceRevision.observe(c, uri)
        val descriptor = c.contentResolver.openAssetFileDescriptor(uri, "r", signal) ?: error("Model unavailable")
        val result = descriptor.use { fd ->
            val known = listOfNotNull(original?.length, prior?.size(), expected.takeIf { it >= 0 },
                fd.length.takeIf { it >= 0 }).distinct()
            require(known.size <= 1) { "Model extent changed" }
            val length = known.firstOrNull() ?: -1L
            val sha = MessageDigest.getInstance("SHA-256")
            val provider = if (md5.isBlank()) null else MessageDigest.getInstance("MD5")
            var totalBytes = 0L
            fd.createInputStream().use { raw ->
                val input = object : InputStream() {
                    override fun read(): Int {
                        active()
                        val value = raw.read()
                        if (value >= 0) {
                            sha.update(value.toByte()); provider?.update(value.toByte())
                            totalBytes = Math.addExact(totalBytes, 1L)
                        }
                        return value
                    }
                    override fun read(target: ByteArray, off: Int, len: Int): Int {
                        active()
                        val n = raw.read(target, off, len)
                        if (n > 0) {
                            sha.update(target, off, n); provider?.update(target, off, n)
                            totalBytes = Math.addExact(totalBytes, n.toLong())
                        }
                        return n
                    }
                }
                val value = decoder(input, length)
                check(totalBytes > 0 && (length < 0 || totalBytes == length) && input.read() == -1)
                if (provider != null) require(NexusCorpusProtocol.hex(provider.digest()) == md5)
                active()
                Read(value, NexusCorpusProtocol.hex(sha.digest()), totalBytes)
            }
        }
        if (original != null) {
            val now = NexusLibraryProvider.selectedOriginal(c, uri)
            check(now.locationId == original.locationId && now.sha256 == result.digest && original.sha256 == result.digest &&
                now.length == result.size && now.displayName == original.displayName && now.mime == original.mime &&
                now.accountKey == original.accountKey && now.sourceKind == original.sourceKind)
        }
        val current = NexusDeviceRevision.observe(c, uri)
        if (prior?.size() != null) check(current?.size() == prior.size())
        if (prior?.modified() != null) check(current?.modified() == prior.modified())
        if (current?.size() != null) check(current.size() == result.size)
        active()
        return result
    }
}
