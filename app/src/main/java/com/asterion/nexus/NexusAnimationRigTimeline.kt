package com.asterion.nexus

/** Last two actually consumed source-plane frames, never a discarded
 * decoder tail or the shot camera's projected raster. A one-frame cut
 * retains one sample until another exists; it cannot invent motion. */
internal object NexusAnimationRigTimeline {
    fun tail(previous:ByteArray?,consumed:ByteArray,stride:Int):ByteArray {
        require(stride>0&&consumed.isNotEmpty()&&consumed.size%stride==0)
        val pair=Math.multiplyExact(2,stride)
        require(previous==null||previous.size==stride||previous.size==pair)
        if(consumed.size>=pair)return consumed.copyOfRange(consumed.size-pair,consumed.size)
        if(previous==null)return consumed.clone()
        return ByteArray(pair).also{out->
            previous.copyInto(out,0,previous.size-stride)
            consumed.copyInto(out,stride)
        }
    }
}
