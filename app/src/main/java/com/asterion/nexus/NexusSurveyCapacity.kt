package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray

/** The regional bank and learned whole-view evidence have separately
 * accounted representations. All distinct admitted sources may contribute;
 * physical grants and the signed-record format, never a demonstration image
 * count, govern admission. */
internal object NexusSurveyCapacity {
    private const val MIB=1L shl 20
    private const val WIRE=64*MIB
    private const val CELLS=16L*14
    private const val LIMIT="The complete regional study does not fit. Free memory or storage, or review File Creator limits. No subset was submitted."
    private fun freeHeap():Long{
        val rt=Runtime.getRuntime()
        return (rt.maxMemory()-(rt.totalMemory()-rt.freeMemory())).coerceAtLeast(0)
    }

    internal fun capacity(type:String,heap:Long,native:Long,work:Long,read:Long,output:Long,space:Long,pagedTransport:Boolean=false):Long{
        val extra=when(type){
            "K01"->48L*4 // at most three landmarks in each cell
            "K04"->3L*4*28+3L*256+2L*8*32 // opponent matrices, original RGB and native contour histograms
            "K02","K03"->0L
            else->return 0
        }
        val entries=CELLS+extra
        // Every row has a hash, geometry, coverage, focal position and
        // nested arrays. Numbers can coexist in the survey, response,
        // structured writer and verification trees. Native also holds
        // fingerprint buckets, per-work summaries and landmark pairs.
        val projectionWire=4L*(32L*32L+64L*64L)*2L+4096L
        val rowWire=1024L+entries*26+projectionWire
        val rowHeap=8192L+entries*224+projectionWire*4
        val rowNative=16_384L+entries*5*48+projectionWire*2+160L*1024+if(type=="K01")48L*47/2*16 else 0L
        fun after(n:Long,base:Long)=(n.coerceAtLeast(0)-base).coerceAtLeast(0)
        val floorWork=if(type=="K01")12_288 else 20_480
        return minOf(after(heap,8*MIB)/rowHeap,after(native,24*MIB)/rowNative,
            work.coerceAtLeast(0)/floorWork,read.coerceAtLeast(0)/rowWire,
            output.coerceAtLeast(0)/rowWire,after(space,4*MIB)/rowWire,
            if(pagedTransport&&type=="K03")Long.MAX_VALUE else WIRE/rowWire,1_000_000L/CELLS)
    }

    fun check(c:Context,type:String,admission:NexusNativeTaskOptions.Admission,
              count:Long,signal:CancellationSignal,pagedTransport:Boolean=false){
        NexusPhoneBudget.ready(c,signal)
        val r=admission.resources
        val room=capacity(type,freeHeap(),minOf(NexusResidentBudget.unclaimed(c),r.getLong("memory_bytes")),
            r.getLong("work"),r.getLong("read_bytes"),r.getLong("output_bytes"),
            NexusPhoneBudget.spendable(c.noBackupFilesDir),pagedTransport)
        require(count in 1L..room){"$LIMIT Current estimate: $room complete observations including earlier work."}
        if(type=="K02")require(count%2==0L){"Complete each before and after pair"}
    }

    /** An envelope, not a promise that the raster fits. Native conditioning
     * splits the *remaining* allowance into physical-read and numeric work;
     * at least one numerical unit is required per decoded source pixel. The
     * real codec, colour, filter and read costs are independently metered.
     * Neither the whole encoded original nor a width × height image is
     * allocated in the Android heap. */
    internal fun canonicalPixels(work:Long):Long{
        require(work>0)
        return (work-work/2L).also{require(it>=32L*32L*4L){"Insufficient image projection work"}}
    }

    fun hostHeapGrant(signal:CancellationSignal):Long{
        signal.throwIfCanceled();return freeHeap().also{require(it>0){LIMIT}}
    }

    fun beforeParse(raw:String,signal:CancellationSignal){
        signal.throwIfCanceled()
        require(raw.length.toLong()<=minOf(WIRE,freeHeap()/16L)){LIMIT}
    }

    /** Source-order tie breaking and arithmetic match the historical
     * projection selection. No boxed feature vector per cell, no copy
     * of the bank, and no NxN matrix. */
    internal fun selection(groups:Int,limit:Int,features:(Int)->DoubleArray,check:()->Unit):IntArray{
        require(groups>=0&&limit in 0..groups)
        if(limit==0)return IntArray(0)
        val rows=Array(groups){i->
            if(i%64==0)check()
            features(i).also{row->require(row.isNotEmpty()&&row.all{it.isFinite()})}
        }
        val chosen=IntArray(limit)
        val nearest=DoubleArray(groups){Double.POSITIVE_INFINITY}
        var current=groups-1
        repeat(limit){pass->
            chosen[limit-1-pass]=current
            val pivot=rows[current]
            var best=0
            for(i in rows.indices){
                if(i%64==0)check()
                val row=rows[i]
                require(row.size==pivot.size)
                var d=0.0
                for(k in row.indices){
                    val diff=row[k]-pivot[k]
                    d+=diff*diff
                }
                nearest[i]=if(i==current)-1.0 else minOf(nearest[i],d)
                if(nearest[i]>nearest[best])best=i
            }
            current=best
        }
        return chosen
    }

    fun wholeViews(bank:JSONArray,first:Int,size:Int,used:Int,signal:CancellationSignal):IntArray{
        require(size in 1..2&&used>=0&&first in 0..bank.length())
        val count=bank.length()-first
        require(count%size==0)
        // All admitted observations, in original source/pair order. There
        // is no benefit to quadratic farthest-first selection when every
        // source can receive the whole-view measurement. In particular,
        // the most recent control stays last instead of becoming teaching.
        return IntArray(count){i->if(i%64==0)signal.throwIfCanceled();first+i}
    }
}
