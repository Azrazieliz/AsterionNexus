package com.asterion.nexus

import org.json.JSONObject

/** The actual signed window observer accepts one second at 48 kHz. A
 * chronological, overlapping source clock retains transitions near window
 * edges; the last partial interval is still real source, not a padded event.
 * This is fit-side coverage, not an assembled or independently true transcript.
 */
internal object NexusVoiceWindowCoverage {
    const val WINDOW=48000L
    const val STRIDE=36000L
    const val POLICY="nexus.voice-observed-window-coverage/1"
    data class Span(val start:Long,val end:Long){val frames:Int get()=Math.toIntExact(end-start)}
    data class Cursor(val totalFrames:Long,val nextOrdinal:Long=0L){
        init{require(totalFrames>0&&nextOrdinal in 0..windows(totalFrames))}
        val expectedWindows:Long get()=windows(totalFrames)
        val complete:Boolean get()=nextOrdinal==expectedWindows
        val through:Long get()=if(nextOrdinal==0L)0L else span(totalFrames,nextOrdinal-1).end
        fun next():Span?=if(complete)null else span(totalFrames,nextOrdinal)
        fun advance(observed:Span):Cursor{
            require(!complete&&observed==next()) { "The exact sequential acoustic window is not the pending original interval." }
            return copy(nextOrdinal=Math.addExact(nextOrdinal,1))
        }
        fun body():JSONObject=JSONObject().put("policy",POLICY).put("totalFrames",totalFrames).put("expectedWindows",expectedWindows)
            .put("nextOrdinal",nextOrdinal).put("coveredThrough",through).put("complete",complete)
            .put("claimsWholeTranscript",false).put("independentTruth",false)
    }
    fun windows(frames:Long):Long{
        require(frames>0)
        if(frames<=WINDOW)return 1L
        // Ceiling division without an overflow at very long original clocks.
        val remaining=frames-WINDOW
        return 1L+remaining/STRIDE+(if(remaining%STRIDE==0L)0L else 1L)
    }
    fun span(frames:Long,ordinal:Long):Span{
        require(ordinal in 0 until windows(frames))
        val start=Math.multiplyExact(ordinal,STRIDE)
        val end=start+minOf(WINDOW,frames-start)
        require(end>start&&end<=frames)
        return Span(start,end)
    }
    /** Observation commits before cursor commits. If the second step is
     * interrupted, the same exact receipt is reopened by the caller next
     * visit, rather than fabricating progress or recomputing the original. */
    fun advance(initial:Cursor,visits:Int,check:()->Unit,observe:(Span)->Boolean,checkpoint:(Cursor)->Unit):Cursor{
        require(visits>0)
        var cursor=initial;var visited=0
        while(!cursor.complete&&visited<visits){
            check();val span=checkNotNull(cursor.next())
            if(!observe(span))break
            val next=cursor.advance(span);checkpoint(next);cursor=next;visited++
        }
        return cursor
    }
    fun reopen(body:JSONObject,totalFrames:Long):Cursor{
        require(body.getString("policy")==POLICY&&body.getLong("totalFrames")==totalFrames&&
            !body.getBoolean("claimsWholeTranscript")&&!body.getBoolean("independentTruth"))
        val cursor=Cursor(totalFrames,body.getLong("nextOrdinal"))
        require(body.getLong("expectedWindows")==cursor.expectedWindows&&body.getLong("coveredThrough")==cursor.through&&body.getBoolean("complete")==cursor.complete)
        return cursor
    }
}
