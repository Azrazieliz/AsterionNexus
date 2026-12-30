package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Narrow semantic objectives are not tool calls. The permitted producer
 * owns all source selection, access, construction and verification. */
internal object NexusIntentContract {
    val kinds=setOf("creative","character","learning","research","acquisition")
    val creative=setOf("E01","E02","E03","E04","E05","E06","E07")
    val mutations=setOf("create","correct","pause","resume","cancel")
    fun keys(row:JSONObject)=row.keys().asSequence().toSet()
    private fun expect(row:JSONObject,required:Set<String>,optional:Set<String> = emptySet()){
        require(keys(row).containsAll(required)&&keys(row).all{it in required||it in optional})
    }
    fun id(row:JSONObject,key:String):String=string(row,key,36).also{require(UUID.fromString(it).toString()==it)}
    private fun string(row:JSONObject,key:String,max:Int=Int.MAX_VALUE):String{
        val v=row.get(key);require(v is String&&v.isNotBlank()&&v.length<=max&&v.none{it.code<32&&it !in "\t\n\r"});return v
    }
    private fun number(row:JSONObject,key:String,min:Long,max:Long):Long{
        val v=row.get(key);require(v is Long||v is Int);return (v as Number).toLong().also{require(it in min..max)}
    }
    data class Definition(val kind:String,val mode:String,val scope:JSONObject,val intervalMs:Long?){
        fun wire()=JSONObject().put("kind",kind).put("mode",mode).put("scope",scope).apply{intervalMs?.let{put("intervalMs",it)}}
    }
    data class Mutation(val id:String,val event:String,val expectedRevision:Long,val action:String,val definition:Definition?,val expectedAuthority:String?=null)
    data class RequiredOriginal(val work:String,val member:String,val sha256:String,val bytes:Long,
                                val compositionSupport:RequiredOriginal?=null){
        fun wire():JSONObject=JSONObject().put("work",work).put("member",member).put("sha256",sha256).put("bytes",bytes)
            .apply{compositionSupport?.let{put("role","composition-theme").put("supportingOriginal",it.wire())}}
    }
    fun requiredOriginal(row:JSONObject):RequiredOriginal {
        fun exact(r:JSONObject,key:String)=string(r,key,64).also{require(it.matches(Regex("[0-9a-f]{64}")))}
        fun single(r:JSONObject):RequiredOriginal {
            expect(r,setOf("work","member","sha256","bytes"))
            return RequiredOriginal(exact(r,"work"),exact(r,"member"),exact(r,"sha256"),number(r,"bytes",1,Long.MAX_VALUE))
        }
        if(!row.has("role")&&!row.has("supportingOriginal"))return single(row)
        expect(row,setOf("work","member","sha256","bytes","role","supportingOriginal"))
        require(row.getString("role")=="composition-theme")
        val target=single(JSONObject(row.toString()).apply{remove("role");remove("supportingOriginal")})
        val support=single(row.getJSONObject("supportingOriginal"))
        require(target.sha256!=support.sha256&&target.work!=support.work)
        return target.copy(compositionSupport=support)
    }
    fun definition(row:JSONObject):Definition{
        expect(row,setOf("kind","mode","scope"),setOf("intervalMs"))
        val kind=string(row,"kind",20).also{require(it in kinds)}
        val mode=string(row,"mode",20)
        val scope=row.getJSONObject("scope")
        val result=when(kind){
            "creative"->{
                require(mode in setOf("once","recurring"))
                expect(scope,setOf("profile","brief"),setOf("project","writingKind","requiredOriginal"))
                val profile=string(scope,"profile",3).also{require(it in creative)}
                val brief=string(scope,"brief")
                JSONObject().put("profile",profile).put("brief",brief).apply{
                    if(scope.has("project"))put("project",id(scope,"project"))
                    if(scope.has("requiredOriginal")){
                        // Specific current owner-requested work only. A
                        // recurring objective cannot become a standing
                        // authorization to acquire disliked references.
                        val source=requiredOriginal(scope.getJSONObject("requiredOriginal"))
                        require(mode=="once"&&(if(source.compositionSupport==null)profile in setOf("E03","E04")else profile in setOf("E01","E02")))
                        put("requiredOriginal",source.wire())
                    }
                    if(scope.has("writingKind")){
                        require(profile=="E07");put("writingKind",string(scope,"writingKind",30).also{require(it in setOf("light-novel","lyrics","game-script"))})
                    }
                }
            }
            "learning"->{
                require(mode=="once")
                val profile=string(scope,"profile",3).also{require(it.matches(Regex("E0[1-9]")))}
                val source=string(scope,"source",20).also{require(it in setOf("local","native","local-request"))}
                if(source!="native")require(profile in setOf("E03","E04","E06","E09"))
                if(source=="local-request"){
                    // Explicit owner-confirmed local exercises only. The
                    // ordinary signed library training and evaluation grants
                    // cannot be manufactured by this instruction.
                    expect(scope,setOf("profile","source"))
                    JSONObject().put("profile",profile).put("source",source)
                }else{
                    expect(scope,setOf("profile","source","target","pin"))
                    val target=if(source=="local")id(scope,"target")else string(scope,"target",64).also{require(NexusCorpusProtocol.sha.matches(it))}
                    JSONObject().put("profile",profile).put("source",source).put("target",target)
                        .put("pin",string(scope,"pin",64).also{require(NexusCorpusProtocol.sha.matches(it))})
                }
            }
            "research"->{
                require(mode=="once")
                expect(scope,setOf("target","pin"))
                JSONObject().put("target",string(scope,"target",64).also{require(NexusCorpusProtocol.sha.matches(it))})
                    .put("pin",string(scope,"pin",64).also{require(NexusCorpusProtocol.sha.matches(it))})
            }
            "acquisition"->{
                require(mode=="maintenance")
                expect(scope,setOf("module","target","pin"))
                JSONObject().put("module",string(scope,"module")).put("target",string(scope,"target"))
                    .put("pin",string(scope,"pin",64).also{require(NexusCorpusProtocol.sha.matches(it))})
            }
            else->{
                require(mode in setOf("once","maintenance"))
                expect(scope,setOf("series","character"),setOf("imageIds"))
                val series=string(scope,"series",100).also{require(it.matches(Regex("SE[0-9]+(?:-[0-9]+)?")))}
                val character=string(scope,"character",100).also{require(it.matches(Regex("CH[0-9]+(?:-[0-9]+)?")))}
                val ids=if(scope.has("imageIds"))scope.getJSONArray("imageIds")else JSONArray()
                val exact=(0 until ids.length()).map{i->val v=ids.get(i);require(v is Int&&v>0);v}
                require(exact.distinct().size==exact.size)
                JSONObject().put("series",series).put("character",character).put("imageIds",JSONArray(exact.sorted()))
            }
        }
        val interval=if(mode=="recurring")number(row,"intervalMs",1,Long.MAX_VALUE/2) else null
        if(interval==null)require(!row.has("intervalMs"))
        return Definition(kind,mode,result,interval)
    }
    fun mutation(row:JSONObject):Mutation{
        expect(row,setOf("schema","objectiveId","eventId","expectedRevision","action","ownerConfirmed"),setOf("definition","expectedAuthority"))
        require(row.get("ownerConfirmed")==true)
        val action=string(row,"action",20).also{require(it in mutations)}
        val def=if(action in setOf("create","correct"))definition(row.getJSONObject("definition")) else null
        if(def==null)require(!row.has("definition"))
        return Mutation(id(row,"objectiveId"),id(row,"eventId"),number(row,"expectedRevision",0,Long.MAX_VALUE-1),action,def,
            if(row.has("expectedAuthority"))id(row,"expectedAuthority")else null)
    }
    /** A point consultation of the existing autonomous K07/K01 maintenance
     * task. No duplicate semantic queue, optional taste or synthetic approval. */
    fun maintenance(row:JSONObject):Pair<String,String>{
        expect(row,setOf("schema","series","character"))
        val series=string(row,"series",100).also{require(it.matches(Regex("SE[0-9]+(?:-[0-9]+)?")))}
        val character=string(row,"character",100).also{require(it.matches(Regex("CH[0-9]+(?:-[0-9]+)?")))}
        return series to character
    }
    data class Query(val kind:String,val id:String?,val offset:Int,val limit:Int,val expectedAuthority:String?=null,
        val expectedStateRevision:Long?=null,val consultGeneration:Long?=null)
    fun query(row:JSONObject):Query{
        expect(row,setOf("schema","kind"),setOf("objectiveId","offset","limit","expectedAuthority","expectedStateRevision","consultGeneration"))
        val k=string(row,"kind",20).also{require(it in kinds)}
        val authority=if(row.has("expectedAuthority"))id(row,"expectedAuthority")else null
        val revision=if(row.has("expectedStateRevision"))number(row,"expectedStateRevision",0,Long.MAX_VALUE)else null
        val objective=if(row.has("objectiveId"))id(row,"objectiveId")else null
        val generation=if(row.has("consultGeneration"))number(row,"consultGeneration",1,Long.MAX_VALUE)else null
        require(revision==null||authority!=null)
        // Actual current result consultation is a point read, not another
        // work request or a grant of access to the underlying original.
        require(generation==null||objective!=null&&authority!=null&&revision!=null)
        return Query(k,objective,if(row.has("offset"))number(row,"offset",0,(Int.MAX_VALUE-50).toLong()).toInt()else 0,
            if(row.has("limit"))number(row,"limit",1,50).toInt()else 20,authority,revision,generation)
    }
}
