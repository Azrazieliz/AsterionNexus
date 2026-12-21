package com.asterion.nexus

import org.json.JSONObject

/** Check every authored field against E04Take's lossless canonical form.
 * A compatible reference file or managed task object is not run authority. */
internal object NexusSignedE04Contract {
    private val p=NexusCorpusProtocol
    val profiles=setOf("K01","K02","K03","K04","K06")
    private const val WITNESS="nexus.e04-signed-task/1"
    private val pinFields=arrayOf("profile","namespace","revision","sha256","bytes","manifestChunk")
    private val closureFields=listOf("profile","namespace","revision","sha256","manifestChunk")
    private fun JSONObject.exact(vararg keys:String){require(this.keys().asSequence().toSet()==keys.toSet())}
    private fun JSONObject.whole(key:String):Long=when(val value=get(key)){
        is Int->value.toLong()
        is Long->value
        else->error("Expected an exact signed integer.")
    }
    fun physical(row:JSONObject,withPath:Boolean=false):JSONObject{
        if(withPath)row.exact(*pinFields,"path")else row.exact(*pinFields)
        require(row.get("profile") in profiles&&p.uuid.matches(row.getString("namespace"))&&row.whole("bytes")>0)
        for(field in listOf("sha256","revision","manifestChunk"))require(p.sha.matches(row.getString(field)))
        return JSONObject().apply{for(field in pinFields)put(field,row.get(field))}
    }

    data class Accepted(private val authored:String,private val receipt:String,private val pins:List<String>,
                        val notBefore:Long,val expires:Long){
        fun evidence()=JSONObject(receipt)
        fun sourcePins()=pins.map(::JSONObject)
        fun take():E04Take{
            val row=JSONObject(authored)
            require(!row.has("signedTask")&&!row.has("brief")&&!row.has("parent")&&!row.has("reviseOnly")&&!row.has("repair")){
                "This approved task is a new timed sequence, not a local Director revision or Control brief."
            }
            val take=E04Take.read(row)
            require(p.same(row,take.json())&&take.shots.none{it.surface?.motionMap!=null}){
                "The actual Animation edition cannot interpret all of the signed plan unchanged."
            }
            require(take.knowledge==sourcePins().map{it.getString("sha256")}){"These exact Animation Knowledge revisions are required."}
            return take.copy(signedTask=p.digest(evidence()))
        }
        fun current(now:Long){require(now in notBefore until expires){"This exact Animation task approval is no longer current."}}
        fun closure(actual:List<JSONObject>){
            val exact=sourcePins()
            require(exact.size==actual.size&&exact.indices.all{i->
                closureFields.all{key->actual[i].get(key)==exact[i].get(key)}
            }){"The approved Animation Knowledge closure changed."}
        }
    }

    fun read(reply:JSONObject,staged:JSONObject,receiver:JSONObject,project:String,now:Long):Accepted{
        val selected=physical(staged,withPath=true)
        reply.exact("schema","carrier","task","taskDigest","body")
        require(reply.get("schema")=="nexus.signed-task-readback/1"&&p.same(selected,physical(reply.getJSONObject("carrier"))))
        receiver.exact("profile","namespace","revision","sha256")
        val owner=receiver.getString("namespace")
        require(receiver.get("profile")=="E04"&&p.uuid.matches(owner)&&
            p.sha.matches(receiver.getString("revision"))&&p.sha.matches(receiver.getString("sha256")))
        require(project.isEmpty()||p.uuid.matches(project))
        val namespace=selected.getString("namespace")
        val task=reply.getString("task")
        val prefix="$namespace:"
        require(owner!=namespace&&task.startsWith(prefix)&&p.uuid.matches(task.removePrefix(prefix)))
        val digest=reply.getString("taskDigest").also{require(p.sha.matches(it))}
        val body=reply.getJSONObject("body")
        body.exact("schema","purpose","issuer","epoch","notBefore","expiresAt","carrier","receiver","project","sources","request")
        val issuer=body.getString("issuer")
        val start=body.whole("notBefore")
        val end=body.whole("expiresAt")
        require(start>=0&&body.whole("epoch")>=0&&p.uuid.matches(issuer)&&issuer!=owner&&issuer!=namespace)
        require(body.get("schema")=="nexus.signed-task/1"&&body.get("purpose")=="run"&&body.get("project")==project&&
            p.same(body.getJSONObject("receiver"),receiver)&&p.same(body.getJSONObject("carrier"),JSONObject()
                .put("profile",selected.get("profile")).put("namespace",namespace).put("object",task)))
        val roster=body.getJSONArray("sources")
        require(roster.length()<=256)
        val seen=mutableSetOf(owner,namespace)
        val pins=List(roster.length()){i->
            val row=roster.getJSONObject(i)
            row.exact(*pinFields,"role")
            require(row.get("role")=="conditioning"&&seen.add(row.getString("namespace")))
            p.canonical(physical(p.copy(row).apply{remove("role")}))
        }
        val q=body.getJSONObject("request")
        require(q.get("project")==project)
        val witness=JSONObject().put("schema",WITNESS).put("carrier",selected).put("receiver",receiver)
            .put("task",task).put("taskDigest",digest).put("issuer",issuer).put("project",project)
            .put("expiresAt",end).put("sources",roster)
        return Accepted(p.canonical(q),p.canonical(witness),pins,start,end).also{it.current(now);it.take()}
    }

    fun publication(take:E04Take,record:JSONObject){
        val witness=record.optJSONObject("signedTask")
        require(if(take.signedTask==null)!record.has("signedTask") else
            witness!=null&&witness.get("schema")==WITNESS&&witness.get("project")==take.project&&
                p.digest(witness)==take.signedTask){"The retained animation has different signed task authority."}
    }
}
