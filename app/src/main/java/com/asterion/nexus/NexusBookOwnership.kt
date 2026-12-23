package com.asterion.nexus

import android.content.Context
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxSearchIndex
import java.util.Locale

/** Recognize an owned numbered edition, not a similarly named series. This
 * positive evidence is read locally from the same directory catalogue used
 * by Rounder. No case of an unknown/missing row invents a download receipt. */
internal object NexusBookOwnership {
    private val format=Regex("(?i)\\.(epub|cbz|zip|pdf)$")
    private val explicit=Regex("(?i)^(.+?)[ ._\\-]+(vol(?:ume)?\\.?|v|chapter|ch\\.?)[ ._\\-]*(\\d{1,5})(?:[ ._\\-]+)?$")
    private val terminal=Regex("^(.+?)[ ._\\-]+(\\d{1,5})$")
    private val brackets=Regex("^(.+?)[ ._\\-]*[\\[(](\\d{1,5})[\\])]$")
    data class Edition(val title:String,val part:Int,val format:String,val kind:String?=null){
        val key get()=title.lowercase(Locale.ROOT).replace(Regex("[ ._\\-]+")," ").trim() to part
    }
    fun edition(raw:String,expectedFormat:String?=null):Edition?{
        val suffix=format.find(raw)?.groupValues?.get(1)?.lowercase(Locale.ROOT)
        val type=(suffix?:expectedFormat)?.let{if(it=="cbz")"zip" else it}?:return null
        val stem=raw.replace(format,"").trim()
        val explicitPart=explicit.matchEntire(stem)
        val match=explicitPart?:listOf(terminal,brackets).firstNotNullOfOrNull{it.matchEntire(stem)}?:return null
        val title=match.groupValues[1].trim(' ','-','_','.')
        val part=match.groupValues[if(explicitPart!=null)3 else 2].toIntOrNull()?.takeIf{it>0}?:return null
        val kind=explicitPart?.groupValues?.get(2)?.lowercase(Locale.ROOT)?.let{if(it.startsWith("ch"))"chapter" else "volume"}
        if(title.length<2)return null
        return Edition(title,part,type,kind)
    }
    /** Local preference evidence, independent of Core or a manual interest
     * prompt. A retained TeraBox book is a meaningful series signal. */
    fun recentSeries(c:Context):List<String> = FgTeraboxClient.accounts(c).flatMap{account->
        runCatching{
            FgTeraboxSearchIndex(c,FgTeraboxClient.forScope(c,account.scope),account.scope,null).use{index->
                index.retainedRecentBookNames(24).mapNotNull{edition(it)?.title}
            }
        }.getOrDefault(emptyList())
    }.distinct()

    enum class State { OWNED, MISSING, UNKNOWN, NOT_NUMBERED }

    /** Do not confuse an incomplete or disconnected catalogue with absence.
     * Only the autonomous numbered release path waits for this evidence;
     * a direct owner-requested download is not blocked by the index. */
    fun state(c:Context,area:String,name:String,title:String):State{
        val type=when(area){"BOOKS"->"epub";"COMICS"->"zip";else->return State.NOT_NUMBERED}
        val candidate=edition(name,type)?:edition(title,type)?:return State.NOT_NUMBERED
        if(candidate.format!=type)return State.NOT_NUMBERED
        val prefixes=listOf(candidate.title,candidate.title.replace('_',' '),candidate.title.replace(' ','_')).distinct()
        val accounts=runCatching{FgTeraboxClient.accounts(c)}.getOrDefault(emptyList())
        if(accounts.isEmpty())return State.UNKNOWN
        var complete=true
        for(account in accounts){
            val result=runCatching{
                FgTeraboxSearchIndex(c,FgTeraboxClient.forScope(c,account.scope),account.scope,null).use{index->
                    val frontier=index.previewFrontier()
                    val found=prefixes.any{prefix->index.retainedBookNames(prefix).any{stored->
                        edition(stored)?.let{it.format==candidate.format&&it.key==candidate.key&&
                            (it.kind==null||candidate.kind==null||it.kind==candidate.kind)}==true
                    }}
                    val current=index.previewFrontier()
                    found to (frontier.complete&&current.complete&&current.generation==frontier.generation&&current.revision==frontier.revision)
                }
            }.getOrNull()
            if(result?.first==true)return State.OWNED
            if(result?.second!=true)complete=false
        }
        return if(complete)State.MISSING else State.UNKNOWN
    }

    fun owned(c:Context,area:String,name:String,title:String):Boolean=state(c,area,name,title)==State.OWNED

    data class Request(val area:String,val name:String,val title:String)
    /** A suggestions page may contain many releases from the same series.
     * Open the retained index once per account, share the exact series
     * prefix lookup within this batch, and return positive ownership only. */
    fun ownedBatch(c:Context,requests:List<Request>,signal:android.os.CancellationSignal?):Set<Request>{
        val numbered=requests.distinct().mapNotNull{r->
            val type=when(r.area){"BOOKS"->"epub";"COMICS"->"zip";else->return@mapNotNull null}
            val parsed=edition(r.name,type)?:edition(r.title,type)?:return@mapNotNull null
            if(parsed.format!=type)null else r to parsed
        }
        if(numbered.isEmpty())return emptySet()
        val accounts=runCatching{FgTeraboxClient.accounts(c)}.getOrDefault(emptyList())
        val owned=hashSetOf<Request>()
        fun current(){
            signal?.throwIfCanceled()
            if(Thread.currentThread().isInterrupted)throw InterruptedException("Book ownership lookup stopped")
        }
        for(account in accounts){
            current()
            try{
                FgTeraboxSearchIndex(c,FgTeraboxClient.forScope(c,account.scope),account.scope,null).use{index->
                    val cache=hashMapOf<String,List<Edition>>()
                    fun editions(prefix:String):List<Edition>{
                        current()
                        return cache.getOrPut(prefix.lowercase(Locale.ROOT)){
                            index.retainedBookNames(prefix).mapNotNull{edition(it)}
                        }
                    }
                    val found=hashSetOf<Request>()
                    val frontier=index.previewFrontier()
                    for((request,candidate) in numbered){
                        current()
                        if(request in owned)continue
                        val prefixes=listOf(candidate.title,candidate.title.replace('_',' '),candidate.title.replace(' ','_')).distinct()
                        if(prefixes.any{prefix->editions(prefix).any{stored->
                                stored.format==candidate.format&&stored.key==candidate.key&&
                                    (stored.kind==null||candidate.kind==null||stored.kind==candidate.kind)
                            }})found.add(request)
                    }
                    val after=index.previewFrontier()
                    // A concurrent generation or delta change requires a
                    // fresh check; never filter a candidate on a stale row.
                    if(frontier.generation==after.generation&&frontier.revision==after.revision)owned.addAll(found)
                }
            }catch(cancelled:InterruptedException){throw cancelled}
            catch(cancelled:android.os.OperationCanceledException){throw cancelled}
            catch(_:Exception){current()}
        }
        return owned
    }
}
