package com.azrael.pixivdumpsync

import java.security.MessageDigest

internal class PixivFollowingChanged(message:String):java.io.IOException(message)

/** Account-bound offset enumeration; only committed observations advance it.
 * A resumed run rechecks the previous page rather than restarting at zero.
 * Offset pagination is not a provider snapshot: count or boundary drift is
 * explicit, and old observations never delete an existing subscription. */
internal object PixivFollowImport{
    fun digest(page:PixivApi.FollowPage):String=MessageDigest.getInstance("SHA-256")
        .digest(page.profiles.joinToString("\n"){it.userId}.toByteArray(Charsets.UTF_8))
        .joinToString(""){String.format(java.util.Locale.ROOT,"%02x",it.toInt() and 255)}

    data class PageStep(val next:Int,val total:Int,val terminal:Boolean,val changed:Boolean)

    /** The provider cursor counts rows, not unique accounts. Continue past
     * partial overlap; never use raw count as membership proof. */
    fun step(offset:Int,declared:Int,reported:Int,received:Int,newIds:Int,unique:Int):PageStep{
        require(offset>=0&&received>=0&&newIds in 0..received&&unique>=newIds)
        val next=Math.addExact(offset,received)
        val total=if(declared>=0)declared else reported
        val drift=declared>=0&&reported>=0&&declared!=reported
        val terminal=drift||received==0||newIds==0||total>=0&&next>=total
        val changed=terminal&&(drift||unique!=next||total>=0&&total!=unique)
        return PageStep(next,total,terminal,changed)
    }

    fun progress(run:AppDb.FollowRun):String{
        val stage=if(run.visibility=="show")"Public" else "Private"
        val count=if(run.total>=0)" / "+run.total else ""
        return stage+" offset "+run.offset+count+" · "+run.observed+" unique seen · "+run.added+" new this pass"
    }

    fun run(api:PixivApi,db:AppDb,guard:()->Unit,progress:(AppDb.FollowRun)->Unit):AppDb.FollowRun{
        var checkpoint:AppDb.FollowRun?=null
        fun observe(run:AppDb.FollowRun){
            checkpoint=run
            progress(run)
        }
        fun active(){
            guard()
            api.requireCurrentRequest()
        }
        try{
            active()
            val owner=api.currentUserId()
            repeat(2){attempt->
                active()
                var run=db.beginFollowImport(owner)
                observe(run)
                if(run.lastOffset>=0){
                    val boundary=api.followingPage(owner,run.visibility,run.lastOffset)
                    active()
                    if(digest(boundary)!=run.lastDigest||run.total>=0&&boundary.total>=0&&run.total!=boundary.total){
                        run=db.markFollowingChanged(run,::active)
                        observe(run)
                    }
                }
                while(run.state=="active"){
                    active()
                    val page=api.followingPage(owner,run.visibility,run.offset)
                    run=db.commitFollowingObservation(run,page,::active)
                    observe(run)
                    if(run.state=="active")Thread.sleep(120L)
                }
                if(run.state!="changed"||attempt==1)return run
                // Only observed membership drift may start another pass.
                active()
                Thread.sleep(250L)
            }
            throw PixivFollowingChanged("Following changed during verification")
        }catch(failure:Exception){
            if(failure is InterruptedException)Thread.currentThread().interrupt()
            if(!PixivAccountPolicy.cancelled(failure)&&!Thread.currentThread().isInterrupted){
                checkpoint?.takeIf{it.state=="active"}?.let{retained->
                    // The route may now be unavailable, but only the same
                    // account with the same run may record its issue.
                    runCatching{db.recordFollowingProblem(retained,PixivAccountPolicy.issue(failure),guard)}
                }
            }
            throw failure
        }
    }
}
