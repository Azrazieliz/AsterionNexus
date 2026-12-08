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

    fun run(api:PixivApi,db:AppDb,guard:()->Unit,progress:(AppDb.FollowRun)->Unit):AppDb.FollowRun{
        guard()
        val owner=api.currentUserId()
        guard()
        var run=db.beginFollowImport(owner)
        progress(run)
        try{
            if(run.lastOffset>=0){
                val boundary=api.followingPage(owner,run.visibility,run.lastOffset)
                guard()
                if(digest(boundary)!=run.lastDigest||run.total>=0&&boundary.total>=0&&run.total!=boundary.total)
                    throw PixivFollowingChanged("Following boundary changed; retry to enumerate the changed list")
            }
            while(run.state=="active"){
                guard()
                val page=api.followingPage(owner,run.visibility,run.offset)
                run=db.commitFollowingObservation(run,page,guard)
                progress(run)
                if(run.state=="active")Thread.sleep(120L)
            }
            return run
        }catch(e:PixivFollowingChanged){
            db.markFollowingChanged(run)
            throw e
        }
    }
}
