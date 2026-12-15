package com.azrael.pixivdumpsync

import android.content.Context

/** An ID or typed URL is a request for a profile, not proof of it. All
 * network reads finish outside the writer transaction. A changed account,
 * unresolved entry or ambiguous response leaves the whole chosen set alone. */
internal object PixivProfileAdmission {
    enum class Mode { SAVE_PAUSED, NEW_LIVE, ENABLE_LIVE, ADOPT_PAUSED }

    fun save(context:Context,expectedOwner:String?,ids:List<String>,mode:Mode=Mode.SAVE_PAUSED){
        val app=context.applicationContext
        val owner=checkNotNull(expectedOwner){"Connect Pixiv first"}
        fun guard(){
            check(!Thread.currentThread().isInterrupted&&SessionStore.verifiedAccount(app)==owner){
                "Reconnect the original Pixiv account and try again"
            }
        }
        guard()
        require(ids.isNotEmpty()&&ids.distinct().size==ids.size&&
            (mode!=Mode.ADOPT_PAUSED||ids.size==1)){"Choose a Pixiv artist"}
        val api=PixivApi(app,owner)
        val profiles=ids.map{id->
            guard()
            try{
                api.userProfile(id)
            }catch(e:Exception){
                throw IllegalStateException("Could not confirm every artist with Pixiv. No subscriptions changed.",e)
            }
        }
        guard()
        AppDb(app,owner).use{db->
            val sql=db.writableDatabase
            sql.beginTransactionNonExclusive()
            try{
                profiles.forEach{p->
                    guard()
                    if(mode==Mode.ADOPT_PAUSED)db.adoptLegacyArtist(p.userId)
                    db.addArtist(p.userId,label=p.name,avatarUrl=p.imageUrl,activate=mode==Mode.NEW_LIVE)
                    if(mode==Mode.ENABLE_LIVE)db.setArtistSync(p.userId,true)
                    check(db.artist(p.userId)?.pixivAccount==owner){"Artist could not be retained"}
                }
                guard()
                sql.setTransactionSuccessful()
            }finally{sql.endTransaction()}
        }
    }
}
