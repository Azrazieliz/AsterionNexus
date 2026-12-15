package com.asterion.nexus

import android.content.Context
import android.content.Intent
import androidx.lifecycle.ViewModel
import com.azrael.pixivdumpsync.AppDb
import com.azrael.pixivdumpsync.SessionStore
import com.azrael.pixivdumpsync.XPhotoQueue
import com.azrael.pixivdumpsync.XProfileUrlPolicy
import java.net.URI

/** A share is an editable draft only. Never use inbound extras as a route,
 * module, queue/worker authorization, login or storage destination. */
internal object NexusSharedLink {
    private val prefix=Regex("(?i)(?:https?://|magnet:\\?)")
    private val userPath=Regex("^/(?:[a-z]{2}/)?users/([1-9][0-9]{0,18})/?$")

    /** Permit a separate title line. Never silently pick one of several
     * addresses, remove a query, coerce embedded text, or drop a fragment. */
    fun draft(text:String?):String{
        if(text.isNullOrBlank())return ""
        val lines=text.lineSequence().map{it.trim()}.filter{prefix.containsMatchIn(it)}
        val only=lines.singleOrNull()?:return ""
        if(prefix.find(only)?.range?.first!=0||
            only.length>4096||only.any{it.isWhitespace()||it.isISOControl()})return ""
        return only
    }

    fun take(intent:Intent):String{
        val raw=runCatching{intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()}.getOrNull()
        runCatching{intent.removeExtra(Intent.EXTRA_TEXT)}
        return draft(raw)
    }

    fun forward(c:Context,source:Intent)=Intent(c,NexusPremiumHomeActivity::class.java).apply{
        action=Intent.ACTION_SEND
        type="text/plain"
        putExtra(Intent.EXTRA_TEXT,take(source))
    }

    data class Profile(val id:String,val pixiv:Boolean){
        val title:String get()=if(pixiv)"Pixiv artist #"+id else "X profile @"+id
    }

    fun profile(value:String):Profile? {
        val uri=runCatching{URI(value)}.getOrNull()?:return null
        if(uri.scheme!="https"||uri.rawQuery!=null||uri.rawFragment!=null||uri.rawUserInfo!=null||uri.port!=-1)return null
        val host=uri.host?.lowercase()?.removePrefix("www.")?:return null
        if(host=="pixiv.net"){
            val id=userPath.matchEntire(uri.rawPath.orEmpty())?.groupValues?.get(1)?:return null
            if(id.toLongOrNull()==null)return null
            return Profile(id,true)
        }
        if(uri.rawPath!=uri.path)return null
        return XProfileUrlPolicy.parse(value)?.let{Profile(it.handle,false)}
    }

    fun owner(c:Context)=SessionStore.verifiedAccount(c)?.takeIf{it.isNotBlank()}

    /** Only the separately selected Save action can call this path. New
     * entries are paused; an existing profile keeps every prior choice. */
    fun save(c:Context,raw:String,expected:Profile,owner:String?):String{
        require(profile(raw)==expected)
        if(!expected.pixiv){
            val changed=XPhotoQueue(c).use{it.addPausedSource(raw)}
            return if(changed)"Saved ${expected.title} with automatic checks off. Choose Sync or Backfill in X."
                else "No change to X sources. Check the profile in X."
        }
        val current=checkNotNull(owner)
        check(current==NexusSharedLink.owner(c))
        return AppDb(c,current).use{db->
            if(db.artist(expected.id)!=null)return@use "Already saved. Existing Pixiv choices are unchanged."
            db.addArtist(expected.id,activate=false)
            check(current==NexusSharedLink.owner(c)&&db.artist(expected.id)!=null)
            "Saved ${expected.title}. Choose Sync or Backfill in Pixiv."
        }
    }
}

/** Survives rotation, never written to Android saved state or preferences. */
internal class NexusLinkDraft:ViewModel(){
    private var held:String?=null
    data class Choice(val website:Boolean,val area:String?)
    private var choice:Choice?=null
    var response:String?=null
    var address:String
        get()=held.orEmpty()
        set(value){
            if(held?.trim()!=value.trim()){choice=null;response=null}
            held=value
        }

    fun prefill(initial:String)=held?:initial
    fun selection(selected:String)=choice?.takeIf{held?.trim()==selected}
    fun store(url:String,website:Boolean,area:String?){
        address=url
        choice=Choice(website,area)
    }

    fun discard(){held=null;choice=null;response=null}
    override fun onCleared(){discard()}
}
