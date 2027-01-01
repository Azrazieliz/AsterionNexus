package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Only frame coordinates scale. The learned tile and per-call budget
 * come from the selected edition. A complete journal is priced even on
 * resume, with no assumption that a selective edit touches fewer tiles. */
internal object NexusCanvasCapacity {
    data class Grid(val revision:String,val w:Int,val h:Int,val artworkHead:String?=null,val packedTexture:Boolean=false){
        init { require(w in 8..4096&&h in 8..4096&&if(artworkHead==null)w*h<=65536 else w.toLong()*h*8+65536<=4L*1024*1024) }

    }
    fun inspect(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal,artwork:Boolean=false,preferredArtworkHead:String?=null,artworkTarget:Pair<Int,Int>?=null,onTextureAvailability:((Boolean)->Unit)?=null,onLatticeAvailability:((Boolean)->Unit)?=null,onAnalyticAvailability:((Boolean)->Unit)?=null,privateReview:NexusArtworkPrivateReview.Opening?=null,onArtworkSteps:((Int,Int)->Unit)?=null):Grid=
        NexusVisualKnowledge.readArtwork(c,pin,signal,privateReview){native->
            val q=JSONObject().put("method","nativeCanvas").put("mode","inspect").put("expected",pin.revision)
            if(artwork)q.put("artworkStudio",true).put("maximumWireBytes",4L*1024*1024).also{preferredArtworkHead?.let{head->q.put("artworkHead",head)}
                artworkTarget?.let{(w,h)->pixels(w,h);q.put("artworkTarget",JSONArray(listOf(w,h)))}}
            val spec=JSONObject(native.request(q.toString()))
            require(spec.getString("revision")==pin.revision)
            onTextureAvailability?.invoke(artwork&&spec.optBoolean("artworkTextureCodec"))
            onLatticeAvailability?.invoke(artwork&&spec.optJSONObject("artworkLattice")?.optString("schema")=="asterion.artwork-shared-heun/1")
            onAnalyticAvailability?.invoke(artwork&&spec.optBoolean("artworkAnalyticFoundation"))
            if(artwork&&onArtworkSteps!=null)onArtworkSteps(spec.getInt("artworkDefaultSteps"),spec.getInt("artworkMaximumSteps"))
            Grid(pin.revision,spec.getInt("width"),spec.getInt("height"),if(artwork)spec.getString("artworkHead") else null,
                artwork&&spec.optBoolean("artworkPackedTextureDetail"))
        }
    /** Only private application paths participate. A SAF/remote original
     * remains a copied evidence lease and cannot reduce this estimate. */
    fun samePrivateVolume(c:Context):Boolean=NexusPhoneBudget.samePrivateVolume(c)
    fun pixels(w:Int,h:Int):Long=NexusFrameExtent.pixels(w,h)
    fun encoded(w:Int,h:Int):Long=NexusFrameExtent.encoded(w,h)
    fun intervals(n:Int,tile:Int):Int=NexusFrameExtent.intervals(n,tile)
    data class Plan(val grid:Grid,val width:Int,val height:Int,val edit:Boolean,val artwork:NexusArtworkPlan?=null){
        val area=pixels(width,height)
        val output=encoded(width,height)
        val original=if(edit)maxOf(output,16L shl 20)else 0L
        val windows:Long
        val peak:Long
        val band=width.toLong()*(24*grid.h+32)+grid.w.toLong()*grid.h*32
        init {
            var w=width;var h=height
            require(artwork==null||!edit)
            var count=if(edit)0L else if(artwork!=null)1L else 3L
            while(true){
                count=Math.addExact(count,Math.multiplyExact(intervals(w,grid.w)+1L,intervals(h,grid.h)+1L))
                if(edit||(w<=grid.w*2&&h<=grid.h*2))break
                w=w/2+w%2;h=h/2+h%2
            }
            if(artwork!=null){
                val full=Math.multiplyExact(intervals(width,grid.w)+1L,intervals(height,grid.h)+1L)
                count=Math.addExact(count,Math.multiplyExact(full,4L+if(artwork.textureCodecAlternative)1L else 0L))
            }
            if(artwork?.sharedFoundationLattice==true)count=Math.addExact(count,4L)
            windows=count
            val journal=Math.multiplyExact(count,grid.w*grid.h*4L+NexusCanvasWindowJournal.OVERHEAD)
            // Two alternating rasters, possible repair, base, temporary PNG
            // and retained copy, plus metadata and the initial layout tiles.
            val rasters=Math.multiplyExact(if(artwork==null)16L else if(artwork.textureCodecAlternative)32L else 24L,area)
            val encodedCopies=Math.multiplyExact(2L,output)
            peak=Math.addExact(journal,Math.addExact(Math.addExact(rasters,encodedCopies),12L shl 20))
        }
        fun peakFor(singleCopy:Boolean):Long=if(singleCopy)peak-output else peak
        fun admit(dir:File,additional:Long,singleCopy:Boolean=false){
            val vm=Runtime.getRuntime()
            val available=vm.maxMemory()-(vm.totalMemory()-vm.freeMemory())
            require(band<available/4){"Not enough free app memory for this scanline band"}
            require(Math.addExact(peakFor(singleCopy),additional)<=NexusPhoneBudget.spendable(dir)){"Insufficient space for the canvas, review and recovery reserve"}
        }
        /** Called only under the exact locked draft. Discount allocated
         * journal bytes, never estimated holes, output aliases or other jobs.
         * Recovery still rehashes each record before using any samples. */
        private fun journalAllocated(dir:File):Long{
            require(dir.canonicalFile==dir.absoluteFile)
            val journal=File(dir,NexusCanvasWindowJournal.FILE)
            require(journal.canonicalFile==journal.absoluteFile)
            if(!journal.exists())return 0L
            val stat=android.system.Os.lstat(journal.path)
            val capacity=Math.multiplyExact(windows,grid.w*grid.h*4L+NexusCanvasWindowJournal.OVERHEAD)
            require(android.system.OsConstants.S_ISREG(stat.st_mode)&&stat.st_nlink.toLong()==1L&&
                stat.st_size in 0L..capacity&&stat.st_blocks>=0)
            return minOf(stat.st_size,Math.multiplyExact(stat.st_blocks,512L))
        }
        fun admitComparison(dir:File){
            require(!edit)
            val vm=Runtime.getRuntime()
            if(band>=(vm.maxMemory()-(vm.totalMemory()-vm.freeMemory()))/4)
                throw NexusResidentBudget.MemoryPressure()
            check(peakFor(true)-journalAllocated(dir)<=NexusPhoneBudget.spendable(dir)){
                "E_STORAGE: free space for the booked comparison canvas and resume."
            }
        }
        fun admitProduction(dir:File,singleCopy:Boolean){
            val vm=Runtime.getRuntime()
            if(band>=(vm.maxMemory()-(vm.totalMemory()-vm.freeMemory()))/4)
                throw NexusResidentBudget.MemoryPressure()
            check(peakFor(singleCopy)-journalAllocated(dir)<=NexusPhoneBudget.spendable(dir)){
                "E_STORAGE: free space for the remaining canvas and publication. Existing progress was kept."
            }
        }
        fun wire()=JSONObject().put("schema","asterion.progressive-frame/1").put("window",JSONArray(listOf(grid.w,grid.h)))
            .put("revision",grid.revision).put("width",width).put("height",height)
    }
}
