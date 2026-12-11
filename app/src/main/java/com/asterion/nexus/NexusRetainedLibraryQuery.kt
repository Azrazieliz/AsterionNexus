package com.asterion.nexus

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/** Operational literal metadata retrieval only. Retained inventory IDs and
 * captured ordinal extents pin every page. Never claims semantic relevance,
 * live provider freshness or native Asterion search support. */
internal object NexusRetainedLibraryQuery{
    private val P=NexusCorpusProtocol
    val orders=listOf("Observation order")+com.openlocal.office.core.FgDirectoryOrder.ORDERS.drop(1)
    data class Source(val collection:String,val kind:String,val root:String,val inventory:String,
                      val count:Long,val state:String,val capture:String,
                      val connectionEpoch:String=NexusCorpusConsent.LEGACY_CONNECTION){
        fun json()=JSONObject().put("collection",collection).put("kind",kind).put("root",root)
            .put("inventory",inventory).put("count",count).put("state",state).put("capture",capture).put("connectionEpoch",connectionEpoch)
    }
    data class Filter(val name:String="",val mimePrefix:String="",val collection:String="",
                      val minimumBytes:Long?=null,val maximumBytes:Long?=null,val order:String="Observation order"){
        init{
            require(name.length<=256&&!name.contains('\u0000'))
            require(mimePrefix.isEmpty()||mimePrefix.matches(Regex("[a-zA-Z0-9.+-]+/")))
            require(collection.isEmpty()||P.uuid.matches(collection))
            require(minimumBytes==null||minimumBytes>=0)
            require(maximumBytes==null||maximumBytes>=0)
            require(minimumBytes==null||maximumBytes==null||minimumBytes<=maximumBytes)
            require(order in orders)
        }
        fun json()=JSONObject().put("name",name).put("mimePrefix",mimePrefix).put("collection",collection)
            .put("minimumBytes",minimumBytes?:JSONObject.NULL).put("maximumBytes",maximumBytes?:JSONObject.NULL)
            // Existing queued native queries retain their exact prior digest.
            .also{if(order!="Observation order")it.put("order",order)}
    }
    data class Pin(val filter:Filter,val sources:List<Source>,val digest:String){
        val covered get()=sources.count{it.state=="READY"}
        // Keep every connection in the integrity digest. Presentation and
        // retry, however, refer only to the selected source population.
        val selected get()=sources.filter{filter.collection.isEmpty()||it.collection==filter.collection}
        fun acceptsOriginal(source:Source,mime:String)=source in selected&&mime.startsWith(filter.mimePrefix)
        val pending get()=selected.any{it.state=="PENDING"||it.state=="SCANNING"}
        val incomplete get()=selected.filter{it.state!="READY"}
        fun emptyMessage()=when{
            selected.isEmpty()->"No connected sources."
            incomplete.isNotEmpty()->"No matches in the observations available so far. Coverage is incomplete."
            else->"No matching saved observations."
        }
    }
    data class Cursor(val digest:String,val source:Int,val nextOrdinal:Long)
    data class Row(val source:Source,val entry:NexusCorpusInventory.Entry)
    data class Page(val rows:List<Row>,val next:Cursor?)
    internal fun pin(filter:Filter,sources:List<Source>):Pin{
        require(sources.map{it.collection}.distinct().size==sources.size)
        require(sources.all{it.count>=0&&it.state in setOf("READY","PENDING","SCANNING","FAILED","NOT_CAPTURED")&&
            (it.inventory.isNotEmpty()||it.count==0L&&it.state=="NOT_CAPTURED")})
        val ordered=sources.sortedBy{it.collection}
        require(filter.collection.isEmpty()||ordered.any{it.collection==filter.collection})
        val digest=P.digest(JSONObject().put("filter",filter.json()).put("sources",JSONArray(ordered.map{it.json()})))
        return Pin(filter,ordered,digest)
    }
    internal fun parseFilter(j:JSONObject):Filter{
        P.keys(j,setOf("name","mimePrefix","collection","minimumBytes","maximumBytes","order"))
        fun optionalText(key:String):String{
            if(!j.has(key))return ""
            val v=j.get(key)
            P.require(v is String,"SCHEMA","Invalid Library filter "+key)
            return v as String
        }
        fun bound(key:String):Long?=if(!j.has(key)||j.isNull(key))null else P.integer(j,key,0,Long.MAX_VALUE)
        return Filter(optionalText("name"),optionalText("mimePrefix"),optionalText("collection"),
            bound("minimumBytes"),bound("maximumBytes"),optionalText("order").ifEmpty{"Observation order"})
    }
    internal fun encodePin(pin:Pin):JSONObject=JSONObject().put("filter",pin.filter.json())
        .put("sources",JSONArray(pin.sources.map{it.json()})).put("digest",pin.digest)
    internal fun decodePin(j:JSONObject):Pin{
        P.keys(j,setOf("filter","sources","digest"))
        val sources=j.getJSONArray("sources")
        P.require(sources.length()<=256,"RESOURCE","Retained Library source extent")
        val parsed=(0 until sources.length()).map{index->
            val s=sources.getJSONObject(index)
            P.keys(s,setOf("collection","kind","root","inventory","count","state","capture","connectionEpoch"))
            Source(P.text(s,"collection",64),P.text(s,"kind",64),P.text(s,"root",8192),s.getString("inventory"),
                P.integer(s,"count",0,Long.MAX_VALUE),P.text(s,"state",32),s.getString("capture"),P.text(s,"connectionEpoch",128))
        }
        val pin=pin(parseFilter(j.getJSONObject("filter")),parsed)
        P.require(pin.digest==P.text(j,"digest",64),"STALE","Retained Library pin changed")
        return pin
    }
    internal fun position(pin:Pin,cursor:Cursor?):Pair<Int,Long>{
        if(cursor==null)return 0 to 0L
        require(cursor.digest==pin.digest&&cursor.source in pin.sources.indices&&cursor.nextOrdinal in 0..pin.sources[cursor.source].count){"Cursor does not belong to this exact retained query"}
        return cursor.source to cursor.nextOrdinal
    }
    fun open(c:Context,filter:Filter):Pin{
        val owner=NexusPartnerBridge.embeddedOwner(c)
        val sources=NexusCorpusInventory.retainedQuerySources(c,owner)
        val result=pin(filter,sources)
        authorize(c,result);return result
    }
    internal fun authorize(c:Context,pin:Pin){
        require(pin.digest==NexusRetainedLibraryQuery.pin(pin.filter,pin.sources).digest){"Retained query was altered"}
        val current=NexusCorpusConsent.scopes(c,NexusPartnerBridge.embeddedOwner(c))
        P.require(current.map{it.id}.toSet()==pin.sources.map{it.collection}.toSet()&&
            pin.sources.all{source->current.any{it.id==source.collection&&it.kind==source.kind&&it.root==source.root&&it.connectionEpoch==source.connectionEpoch}},
            "REVOKED","Authorized Library sources changed; reopen the query")
        NexusCorpusInventory.validateRetainedQuerySources(c,NexusPartnerBridge.embeddedOwner(c),pin.sources)
    }
    fun page(c:Context,pin:Pin,cursor:Cursor?,limit:Int=64):Page{
        require(limit in 1..128)
        authorize(c,pin)
        val owner=NexusPartnerBridge.embeddedOwner(c)
        if(pin.filter.order!="Observation order"){
            position(pin,cursor)
            val found=NexusCorpusInventory.retainedOrderedQuery(c,owner,pin,cursor,limit+1)
            val next=found.getOrNull(limit)?.let{Cursor(pin.digest,pin.sources.indexOf(it.source),it.entry.ordinal)}
            authorize(c,pin)
            return Page(found.take(limit),next)
        }
        val (start,offset)=position(pin,cursor)
        val rows=ArrayList<Row>(limit);var next:Cursor?=null
        for(index in start until pin.sources.size){
            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Library query cancelled")
            val source=pin.sources[index]
            if(source.inventory.isEmpty()||pin.filter.collection.isNotEmpty()&&pin.filter.collection!=source.collection)continue
            val first=if(index==start)offset else 0L
            val available=limit-rows.size
            if(available==0){next=Cursor(pin.digest,index,first);break}
            val found=NexusCorpusInventory.retainedQueryRows(c,owner,source,pin.filter,first,available+1)
            rows.addAll(found.take(available).map{Row(source,it)})
            if(found.size>available){next=Cursor(pin.digest,index,found[available].ordinal);break}
        }
        authorize(c,pin)
        return Page(rows,next)
    }
    fun openOriginal(c:Context,pin:Pin,row:Row):Uri{
        authorize(c,pin)
        require(pin.acceptsOriginal(row.source,row.entry.mime)){"Selected source or media filter changed"}
        val uri=NexusCorpusInventory.openRetainedHostOriginal(c,NexusPartnerBridge.embeddedOwner(c),row.source,row.entry)
        authorize(c,pin);return uri
    }
}
