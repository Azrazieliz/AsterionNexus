package com.azrael.pixivdumpsync

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.azrael.galleryflow.SiteLoginActivity
import com.azrael.galleryflow.SiteSession
import org.json.JSONArray
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.net.URI
import java.security.MessageDigest
import java.util.WeakHashMap

/** Unfinished, explicit publisher sign-in choices. Not a download queue:
 * nothing runs on return from sign-in until the owner selects Retry. */
internal object PublisherAccessReview {
    private const val PREF="asterion_access_retry"
    private const val LEGACY="pending_item"
    private const val LEGACY_SEEN="legacy_review_offered"
    private const val RETURN="return_to_item"
    private const val PREFIX="review:"
    private const val PURPOSE="nexus-publisher-access-v1"
    private fun prefs(c:Context)=c.getSharedPreferences(PREF,Context.MODE_PRIVATE)
    private fun digest(raw:String)=MessageDigest.getInstance("SHA-256")
        .digest(raw.toByteArray(Charsets.UTF_8)).joinToString(""){it.toUByte().toString(16).padStart(2,'0')}

    internal class Request(val item:IndexedItem,val scope:String?,val restricted:Boolean){
        // Subject identity ignores mutable labels and poster URLs but never
        // collapses different source locations, modules, or upload accounts.
        val key get()=keyFor(item,scope)
        fun encode():String=JSONObject().put("purpose",PURPOSE).put("url",item.url)
            .put("title",item.title).put("area",item.area).put("source",item.source)
            .put("kind",item.kind).put("scope",scope).put("restricted",restricted).toString()
        companion object{
            fun keyFor(item:IndexedItem,scope:String?)=PREFIX+digest(JSONArray()
                .put(item.url).put(item.source).put(item.area).put(item.kind).put(scope.orEmpty()).toString())
            fun decode(raw:String,legacy:Boolean=false):Request{
                val data=JSONObject(raw)
                require(if(legacy)!data.has("purpose") else data.getString("purpose")==PURPOSE)
                val item=IndexedItem(data.getString("url"),data.getString("title"),null,
                    data.getString("source"),data.getString("area"),data.optString("kind"),0L,false)
                require(item.area in ModuleOriginalAgents.MODULES&&SourceIndexParser.safe(item.url)&&
                    SourceIndexParser.safe(item.source))
                return Request(item,if(legacy)null else data.optString("scope").takeIf{it.isNotBlank()},
                    !legacy&&data.getBoolean("restricted"))
            }
        }
    }

    // The randomized envelope identifies an exact attempt, even if a newer
    // request for the same item replaces it while a dialog is open.
    internal class Ticket(val key:String,val envelope:String){
        val tag get()=key+":"+digest(envelope)
    }
    private fun current(c:Context,t:Ticket)=prefs(c).getString(t.key,null)==t.envelope
    fun capture(c:Context,item:IndexedItem,scope:String?):Ticket?{
        val key=Request.keyFor(item,scope)
        return prefs(c).getString(key,null)?.let{Ticket(key,it)}
    }
    @Synchronized fun remove(c:Context,t:Ticket?){
        if(t!=null&&current(c,t))prefs(c).edit().remove(t.key).apply()
    }
    fun save(c:Context,request:Request):Ticket{
        val ticket=Ticket(request.key,DirectRetryVault.protect(request.encode()))
        synchronized(this){prefs(c).edit().putString(ticket.key,ticket.envelope).apply()}
        return ticket
    }
    private fun tickets(c:Context)=prefs(c).all.entries.mapNotNull{(key,value)->
        if((key==LEGACY||key.startsWith(PREFIX))&&value is String)Ticket(key,value) else null
    }.sortedBy{it.key}
    fun pending(c:Context):Boolean=runCatching{tickets(c).isNotEmpty()}.getOrDefault(false)

    /** Upgrade only the old, exact entry. Never overwrite a newer sealed
     * selection; unreadable entries stay individually dismissible. */
    private fun read(c:Context,t:Ticket):Pair<Ticket,Request>{
        if(t.key!=LEGACY){
            val request=Request.decode(DirectRetryVault.reveal(t.envelope))
            check(request.key==t.key)
            return t to request
        }
        val prior=Request.decode(t.envelope,true)
        val upgraded=Ticket(prior.key,DirectRetryVault.protect(prior.encode()))
        synchronized(this){
            check(current(c,t))
            val edit=prefs(c).edit().remove(LEGACY)
            if(!prefs(c).contains(upgraded.key))edit.putString(upgraded.key,upgraded.envelope)
            edit.apply()
        }
        return upgraded to prior
    }

    private class Screen {
        val lookup=LatestSuggestionWork()
        var dialog:WeakReference<AlertDialog>?=null
    }
    private val screens=WeakHashMap<Activity,Screen>()
    fun pause(a:Activity){
        val screen=screens.remove(a)?:return
        screen.lookup.close()
        runCatching{screen.dialog?.get()?.dismiss()}
    }
    private fun say(a:Activity,message:String)=Toast.makeText(a,message,Toast.LENGTH_LONG).show()
    fun foreground(a:Activity):Boolean=!a.isFinishing&&!a.isDestroyed&&
        ((a as? androidx.lifecycle.LifecycleOwner)?.lifecycle?.currentState
            ?.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)?:a.hasWindowFocus())

    fun resume(a:Activity){
        if(a.isFinishing||a.isDestroyed)return
        // The return pointer is single-use. Later, dismiss, backgrounding
        // or a failed login must not block every future Home resume.
        runCatching{
            val marker=prefs(a).getString(RETURN,null)
            if(marker!=null){
                prefs(a).edit().remove(RETURN).apply()
                tickets(a).firstOrNull{marker.startsWith(it.key+":")&&it.tag==marker}?.let{open(a,it)}
            }else if(prefs(a).contains(LEGACY)&&!prefs(a).getBoolean(LEGACY_SEEN,false)){
                prefs(a).edit().putBoolean(LEGACY_SEEN,true).apply()
                tickets(a).firstOrNull{it.key==LEGACY}?.let{open(a,it,legacyResume=true)}
            }
        }
    }

    fun open(a:Activity,selected:Ticket?=null,legacyResume:Boolean=false){
        if(a.isFinishing||a.isDestroyed)return
        val existing=screens[a]
        if(existing?.dialog?.get()?.isShowing==true)return
        val ticket=selected?:tickets(a).firstOrNull()
        if(ticket==null){say(a,"No publisher sign-ins waiting");return}
        val screen=existing?:Screen().also{screens[a]=it}
        val app=a.applicationContext
        screen.lookup.submit({read(app,ticket)}){token,result->
            a.runOnUiThread{
                if(screens[a]!==screen||!screen.lookup.isCurrent(token)||a.isFinishing||a.isDestroyed)return@runOnUiThread
                val verified=result.getOrNull()
                val t=verified?.first?:ticket
                if(!current(app,t))return@runOnUiThread
                val request=verified?.second
                val item=request?.item
                val connected=item!=null&&runCatching{SiteSession.bound(app,item.source)}.getOrDefault(false)
                if(legacyResume&&!connected)return@runOnUiThread
                val all=tickets(app)
                val actions=mutableListOf<Pair<String,()->Unit>>()
                val heading=if(item==null)"Publisher request unavailable" else URI(item.source).host
                val message=if(item==null||request==null)"The saved request could not be opened. You can dismiss it or select the original again."
                else buildString{
                    val title=item.title.takeIf{!it.contains("://")}?.filterNot{
                        it.isISOControl()||it in '\u202a'..'\u202e'||it in '\u2066'..'\u2069'
                    }?.take(160)?.trim().orEmpty()
                    append(title.ifBlank{"Selected original"})
                    append("\n\n")
                    append(if(request.restricted)"This publisher did not grant access to the original. Use an account with permission."
                        else "Check your publisher sign-in before retrying the original.")
                    append("\nRetry uses your current connection and folder settings. Signing in alone downloads nothing.")
                    if(!AppPower.enabled(app))append("\nDownloads paused. Resume Nexus to retry.")
                }
                if(item!=null&&request!=null){
                    if(connected&&AppPower.enabled(app))actions.add("Retry this original" to {
                        if(!runCatching{SiteSession.bound(app,item.source)&&AppPower.enabled(app)}.getOrDefault(false))
                            say(a,"Connection changed. Review the request again.")
                        else AuthenticatedItemDownloader.retry(a,request,t)
                    })
                    actions.add((if(connected)"Reconnect publisher" else "Connect publisher") to {
                        prefs(app).edit().putString(RETURN,t.tag).apply()
                        try{a.startActivity(Intent(a,SiteLoginActivity::class.java)
                            .putExtra(SiteLoginActivity.EXTRA_URL,item.source))}
                        catch(_:RuntimeException){
                            if(prefs(app).getString(RETURN,null)==t.tag)prefs(app).edit().remove(RETURN).apply()
                            say(a,"Could not open publisher sign-in.")
                        }
                    })
                }
                if(all.size>1)actions.add("Next request · "+all.size+" waiting" to {
                    val index=all.indexOfFirst{it.key==t.key}
                    open(a,all[(index+1)%all.size])
                })
                actions.add("Forget this retry" to {remove(a,t)})
                // AlertDialog omits its list when setMessage is used. Keep
                // the explanation and choices in the same scrolling surface.
                val body=android.widget.LinearLayout(a).apply{orientation=android.widget.LinearLayout.VERTICAL}
                val ui=NocturneDesign
                body.setPadding(ui.px(a,18),ui.px(a,10),ui.px(a,18),ui.px(a,6))
                body.addView(ui.text(a,message,14f,ui.secondary),ui.lp(a,0))
                val dialog=AlertDialog.Builder(a).setTitle(heading)
                    .setView(android.widget.ScrollView(a).apply{addView(body)})
                    .setNegativeButton("Later",null).create()
                actions.forEachIndexed{index,(label,action)->
                    body.addView(ui.action(a,label,index==0&&item!=null){
                        dialog.dismiss()
                        if(!a.isDestroyed&&!a.isFinishing&&current(a,t))action()
                        else if(!a.isDestroyed&&!a.isFinishing)say(a,"This request changed. Reopen publisher sign-ins.")
                    },ui.lp(a,5))
                }
                screen.dialog=WeakReference(dialog)
                try{dialog.show()}catch(_:android.view.WindowManager.BadTokenException){
                    screen.dialog=null
                }
            }
        }
    }
}
