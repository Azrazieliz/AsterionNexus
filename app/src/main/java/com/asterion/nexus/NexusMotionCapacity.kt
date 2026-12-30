package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject
import java.security.MessageDigest

/** No sampling or truncation of the owner's timeline. This is a host
 * preflight, not authority to exceed any native or storage ledger. */
internal object NexusMotionCapacity {
    private const val FRAME = 32L*32*4
    private const val MASK_FIELDS = 16L
    private const val WIRE = 64L shl 20
    private const val INTERVAL = 18L*17*17*25*18
    private const val NATIVE_FRAME = FRAME*10 + MASK_FIELDS*16384
    private const val JAVA_FRAME = FRAME*16 + MASK_FIELDS*32768
    // The original-raster transport holds only frame URI/digest/clock
    // descriptors during capture; its previews and full rasters are on
    // disk. Reserve a conservative 8 KiB per descriptor for the ordinary
    // pending journal, proof/URI lists and temporary JSON copies. The
    // actual native candidate and full report are separately measured
    // before JNI returns them (including their live host parse costs).
    private const val JAVA_PAGED_SOURCE = 8L shl 10
    private const val REFUSAL="The complete Motion study exceeds the current allowance. Free memory or storage, or review File Creator limits. No frames were skipped."

    private fun freeHeap():Long{
        val runtime=Runtime.getRuntime()
        return (runtime.maxMemory()-(runtime.totalMemory()-runtime.freeMemory())).coerceAtLeast(0)
    }

    internal fun capacity(heap:Long,native:Long,work:Long,reads:Long,output:Long,storage:Long,paged:Boolean=false):Long{
        // Reversible matches need one forward test per grid cell and at
        // least two inverse tests. Retained hex views, transport copies,
        // timeline arrays and native fields stay live through the handoff.
        val room=(native.coerceAtLeast(0)-(12L shl 20)).coerceAtLeast(0)
        val payload=FRAME*2
        return minOf(heap/(if(paged)JAVA_PAGED_SOURCE else JAVA_FRAME),room/NATIVE_FRAME,work/INTERVAL+1,
            reads/payload,output/payload,storage/payload,if(paged)Long.MAX_VALUE else WIRE/(FRAME*8)).coerceAtLeast(0)
    }

    fun available(c:Context,admission:NexusNativeTaskOptions.Admission,signal:CancellationSignal,
                  originalRaster:Boolean=false):Long{
        NexusPhoneBudget.ready(c,signal)
        val r=admission.resources
        return capacity(freeHeap(),minOf(NexusResidentBudget.unclaimed(c),r.getLong("memory_bytes")),
            if(originalRaster)Long.MAX_VALUE else r.getLong("work"),r.getLong("read_bytes"),r.getLong("output_bytes"),
            NexusPhoneBudget.spendable(c.noBackupFilesDir)-(4L shl 20),paged=originalRaster)
    }
    fun check(c:Context,admission:NexusNativeTaskOptions.Admission,frames:Long,signal:CancellationSignal,
              originalRaster:Boolean=false){
        require(frames>=4){"Select four or more consecutive frames"}
        require(frames<=available(c,admission,signal,originalRaster)){REFUSAL}
    }

    fun hostHeapGrant(signal:CancellationSignal):Long{
        signal.throwIfCanceled()
        return freeHeap().also{require(it>0){REFUSAL}}
    }

    fun beforeParse(raw:String,signal:CancellationSignal){
        signal.throwIfCanceled()
        // The immutable native response, structured Kotlin records, host
        // verification view and escaped constructor request can coexist.
        require(raw.length.toLong()<=minOf(WIRE,freeHeap()/24L)){REFUSAL}
    }

    fun checkInline(chunk:JSONObject,remaining:Long,signal:CancellationSignal):Long{
        require(chunk.keys().asSequence().toSet()==setOf("kind","expectedDigest","expectedSha256","motionHex"))
        require(chunk.getInt("kind")==6&&chunk.get("motionHex") is String)
        val text=chunk.getString("motionHex")
        require(text.isNotEmpty()&&text.length%2==0&&text.length/2L<=remaining)
        val sha=MessageDigest.getInstance("SHA-256")
        val page=ByteArray(minOf(32768,text.length/2))
        fun digit(c:Char):Int=when(c){
            in '0'..'9'->c-'0'
            in 'a'..'f'->c-'a'+10
            else->error("Invalid Motion byte encoding")
        }
        var i=0
        while(i<text.length){
            signal.throwIfCanceled()
            val n=minOf(page.size,(text.length-i)/2)
            for(j in 0 until n){
                page[j]=((digit(text[i]) shl 4) or digit(text[i+1])).toByte()
                i+=2
            }
            sha.update(page,0,n)
        }
        require(NexusCorpusProtocol.hex(sha.digest())==chunk.getString("expectedSha256")){"The Motion payload changed"}
        return text.length/2L
    }
}
