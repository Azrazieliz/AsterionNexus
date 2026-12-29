package com.asterion.nexus

import java.util.TreeSet

/** A bounded lexical witness, not a semantic or artistic quality score.
 * Every character of an exact authored literal is examined with token
 * boundaries carried over page splits. Bottom-k sampling bounds resident
 * memory, not manuscript length. The resulting evidence can detect substantial
 * recycled wording, never establish originality simply because it differs. */
internal object NexusOriginalNovelty {
    private const val SAMPLE=256
    private const val N=5
    private const val MIN=32
    private const val START=-3750763034362895579L
    private const val PRIME=1099511628211L
    class Sketch {
        private val set=TreeSet<Long>()
        private val words=LongArray(N)
        private var token=START
        private var inside=false
        private var count=0L
        private fun flush(){
            if(!inside)return
            words[(count%N).toInt()]=token
            count++
            if(count>=N){
                var h=START
                for(i in 0 until N)h=(h xor words[((count+i)%N).toInt()])*PRIME
                if(set.size<SAMPLE||h<set.last()){set.add(h);if(set.size>SAMPLE)set.pollLast()}
            }
            token=START;inside=false
        }
        fun consume(text:String){
            var i=0
            while(i<text.length){
                val cp=text.codePointAt(i);i+=Character.charCount(cp)
                if(Character.isLetterOrDigit(cp)){
                    inside=true;token=(token xor Character.toLowerCase(cp).toLong())*PRIME
                }else flush()
            }
        }
        fun finish():Set<Long>{flush();return set.toSet()}
    }
    fun signature(text:String)=Sketch().apply{consume(text)}.finish()
    /** Comparable bottom-k union; do not score short phrases or isolated
     * stock expressions as repeated long-form content. */
    fun overlap(left:Set<Long>,right:Set<Long>):Double?{
        if(left.size<MIN||right.size<MIN)return null
        val union=(left+right).sorted().take(SAMPLE)
        return union.count{it in left&&it in right}.toDouble()/union.size
    }
    fun substantiallyRepeated(left:Set<Long>,right:Set<Long>)=(overlap(left,right)?:0.0)>=0.8
}
