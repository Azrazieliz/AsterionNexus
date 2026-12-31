package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusAnimationAppearanceHistoryTest {
    private fun raster(r:Int,g:Int,b:Int,a:Int=255)=ByteArray(8*8*4){i->listOf(r,g,b,a)[i%4].toByte()}
    @Test fun actualIntermediateVisibleMaterialIsRecalledAfterOcclusionWithoutFutureOrHiddenRgb(){
        val opening=raster(30,180,30);val blue=raster(30,20,240);val hiddenBlue=raster(30,20,240,0)
        val red=raster(240,15,20);val bank=NexusAnimationAppearanceHistory(opening.size,1L shl 20,8)
        bank.observe(opening,0);bank.observe(blue,1);bank.observe(hiddenBlue,2);bank.observe(red+red,3)
        val request=checkNotNull(bank.request(5,opening,red+red,1L shl 20))
        val frames=request.getJSONArray("frames")
        assertEquals(1,frames.length());val recalled=frames.getJSONObject(0)
        assertEquals(1,recalled.getInt("sourceFrame"))
        assertEquals(blue.toList(),recalled.getString("rgba").chunked(2).map{it.toInt(16).toByte()})
        // Earlier clock cannot receive a future source-plane sample.
        assertNull(bank.request(1,opening,null,1L shl 20))
        // After the actual material reappears there is no redundant memory
        // request for it.
        assertNull(bank.request(5,opening,blue+red,1L shl 20))
        val retained=mutableMapOf<String,ByteArray>();val snapshot=bank.snapshot{sha,rgba->retained[sha]=rgba}
        val reopened=NexusAnimationAppearanceHistory(opening.size,1L shl 20,8)
        reopened.restore(snapshot,5,{checkNotNull(retained[it])})
        assertEquals(request.toString(),reopened.request(5,opening,red+red,1L shl 20)?.toString())
        val noGrant=NexusAnimationAppearanceHistory(opening.size,0,8)
        noGrant.observe(blue,1);assertNull(noGrant.request(5,opening,red+red,0))
    }
    @Test fun equalPaletteAndContrastDifferentSpatialDirectionRetainsPreviouslyVisibleDetail(){
        fun stripe(horizontal:Boolean)=ByteArray(8*8*4){i->
            val p=i/4;val axis=if(horizontal)p/8 else p%8
            if(i%4==3)255.toByte()else if(axis%2==0)20.toByte()else 220.toByte()
        }
        val a=stripe(true);val b=stripe(false)
        val bank=NexusAnimationAppearanceHistory(a.size,1L shl 20,8)
        bank.observe(a,0);bank.observe(b,1);bank.observe(a+ a,2)
        val rows=checkNotNull(bank.request(4,a,a+a,1L shl 20)).getJSONArray("frames")
        assertEquals(1,rows.length());assertEquals(1,rows.getJSONObject(0).getInt("sourceFrame"))
        assertNull(bank.request(4,a,b+a,1L shl 20))
    }
    @Test fun exactFrameBankCanPageFromPrivateStageUnderSmallResidentGrant(){
        val temporary=java.nio.file.Files.createTempDirectory("appearance-fixture").toFile()
        try{
            val stage=java.io.File(temporary,"stage").also{assertTrue(it.mkdir())}
            val retained=java.io.File(temporary,"retained").also{assertTrue(it.mkdir())}
            val backing=NexusAnimationAppearanceHistory.Backing(stage,retained,{_,_->true},{file,data->file.writeBytes(data)})
            fun colour(r:Int,g:Int,b:Int)=ByteArray(128*128*4){i->listOf(r,g,b,255)[i%4].toByte()}
            val a=colour(20,220,50);val b=colour(220,20,50)
            val bank=NexusAnimationAppearanceHistory(a.size,100000,128,backing)
            bank.observe(a,0);bank.observe(b,1)
            assertEquals(2,stage.listFiles()!!.size)
            val frames=checkNotNull(bank.request(2,a,null,1L shl 20)).getJSONArray("frames")
            assertEquals(1,frames.length());assertEquals(1,frames.getJSONObject(0).getInt("sourceFrame"))
            bank.snapshot{sha,bytes->java.io.File(retained,sha).writeBytes(bytes)}
            bank.finish()
            assertEquals(0,stage.listFiles()!!.size)
            assertEquals(2,retained.listFiles()!!.size)
        }finally{temporary.deleteRecursively()}
    }
}
