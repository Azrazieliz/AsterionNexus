package com.asterion.nexus

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import com.asterion.nexus.NexusDownloadV11Contract.LedgerRow
import com.asterion.nexus.NexusDownloadV11Contract.LedgerKey
import com.asterion.nexus.NexusDownloadV11Contract.LedgerDelta

/** Incremental overlay for one source/section/position epoch. It reads
 * individual indexed evidence and the next pending item, never a complete
 * historical roster. Changes go into Page and are committed only by the
 * store's existing source/generation/owner fences. */
internal class NexusDownloadV11CatalogueLedger(context:Context,val state:JSONObject,
                                               pendingKey:(JSONObject)->String) : java.io.Closeable {
    private val store=NexusDownloadV11Store(context)
    private val existingEpoch=state.optString("ledgerEpoch").takeIf{it.matches(Regex("[0-9a-f]{64}"))}
    val epoch=existingEpoch?:NexusCorpusProtocol.digest(state.getString("binding")+"\n"+UUID.randomUUID())
    private val changes=linkedMapOf<LedgerKey,LedgerRow>()
    private val removed=linkedSetOf<LedgerKey>()
    private val cache=hashMapOf<LedgerKey,LedgerRow?>()
    private var sequence=state.optLong("ledgerSequence",0L)
    var pendingCount=state.optLong("pendingCount",0L);private set
    var observedCount=state.optLong("observedCount",0L);private set
    init{
        if(existingEpoch==null){
            // First ordinary visit to an existing cursor imports its exact
            // prior evidence once, preserving order and unresolved cards.
            // Migration only becomes durable with this discovery's normal
            // transaction; no older cursor is reset.
            for(kind in listOf("seen","visitedPages","observedWorks","resolvedCards")){
                val a=state.optJSONArray(kind)?:JSONArray()
                for(i in 0 until a.length())remember(kind,a.getString(i))
                state.remove(kind)
            }
            val pending=state.optJSONArray("pending")?:JSONArray()
            for(i in 0 until pending.length()){
                val row=pending.getJSONObject(i)
                enqueue(pendingKey(row),row)
            }
            state.remove("pending")
            state.put("ledgerEpoch",epoch)
        }
    }
    private fun row(kind:String,key:String):LedgerRow?{
        val identity=LedgerKey(kind,key)
        if(identity in removed)return null
        changes[identity]?.let{return it}
        if(cache.containsKey(identity))return cache[identity]
        val persisted=existingEpoch?.let{store.catalogueRow(it,kind,key)}
        cache[identity]=persisted
        return persisted
    }
    fun has(kind:String,key:String)=row(kind,key)!=null
    /** A replayed virtualized scroll may examine many old exact cards.
     * Do not accumulate a memory cache of every prior observation. */
    fun observed(key:String):Boolean{
        val id=LedgerKey("observedWorks",key)
        if(id in removed)return false
        if(id in changes)return true
        return existingEpoch?.let{store.catalogueRow(it,id.kind,id.key)}!=null
    }
    fun remember(kind:String,key:String):Boolean{
        if(has(kind,key))return false
        val identity=LedgerKey(kind,key)
        removed.remove(identity);changes[identity]=LedgerRow(kind,key)
        if(kind=="observedWorks")observedCount=Math.addExact(observedCount,1L)
        return true
    }
    fun pending(key:String):JSONObject?=row("pending",key)?.value?.let(::JSONObject)
    fun pendingDue(key:String):JSONObject?=row("pending",key)?.takeIf{it.availableAt<=System.currentTimeMillis()}?.value?.let(::JSONObject)
    fun enqueue(key:String,value:JSONObject,moveToTail:Boolean=false,availableAt:Long=0){
        val old=row("pending",key)
        if(old==null)pendingCount=Math.addExact(pendingCount,1L)
        val rank=if(old==null||moveToTail&&pendingCount>1)Math.addExact(sequence,1L).also{sequence=it}else old.sequence
        val identity=LedgerKey("pending",key)
        removed.remove(identity);changes[identity]=LedgerRow("pending",key,value.toString(),rank,availableAt)
    }
    fun removePending(key:String):Boolean{
        if(!has("pending",key))return false
        val identity=LedgerKey("pending",key)
        changes.remove(identity);removed.add(identity);pendingCount--
        return true
    }
    /** Only as many ordered rows as the current overlay/exclusion can hide
     * need to be reopened. A million old candidates never enter memory. */
    fun firstPending(excluding:Set<String> = emptySet()):JSONObject?{
        val limit=Math.addExact(Math.addExact(removed.size,changes.count{it.key.kind=="pending"}),Math.addExact(excluding.size,1))
        val old=(existingEpoch?.let{store.catalogueRows(it,"pending",limit)}?:emptyList()).filter{
            it.key !in excluding&&LedgerKey("pending",it.key) !in removed&&LedgerKey("pending",it.key) !in changes
        }
        val fresh=changes.values.filter{it.kind=="pending"&&it.key !in excluding&&it.availableAt<=System.currentTimeMillis()}
        return (old+fresh).minWithOrNull(compareBy<LedgerRow>{it.availableAt}.thenBy{it.sequence}.thenBy{it.key})?.value?.let(::JSONObject)
    }
    fun finish():LedgerDelta{
        state.put("ledgerEpoch",epoch).put("ledgerSequence",sequence)
            .put("pendingCount",pendingCount).put("observedCount",observedCount)
        return LedgerDelta(epoch,changes.values.toList(),removed.toList())
    }
    override fun close(){store.close()}
}
