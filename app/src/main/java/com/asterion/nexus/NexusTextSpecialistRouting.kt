package com.asterion.nexus

import android.content.Context
import android.util.AtomicFile
import org.asterion.runtime.NativePackage
import org.json.JSONObject
import java.io.File

/** Internal acquired-route continuity. It never grants a different executable
 * revision or marks selected specialists as professionally qualified. */
internal object NexusTextSpecialistRouting{
    private val p=NexusCorpusProtocol
    const val POLICY="asterion.text-specialist-route/1"
    fun plan(native:NativePackage,pin:NexusPrivateReviewSource.Binding):JSONObject?{
        val response=JSONObject(native.request(JSONObject().put("method","nativeTextSpecialistPlan").put("expected",pin.revision).toString()))
        require(response.getString("schema")=="asterion.text-specialist-plan/1"&&response.getString("revision")==pin.revision&&
            response.getString("namespace")==pin.namespace&&response.getString("profile")==pin.profile)
        return response.optJSONObject("route")?.also{check(it,pin)}
    }
    fun check(route:JSONObject,pin:NexusPrivateReviewSource.Binding){
        require(route.getString("policy")==POLICY&&route.getString("revision")==pin.revision&&route.getString("profile")==pin.profile&&
            !route.getBoolean("competenceVerified")&&route.getJSONObject("heads").length()>0)
        route.getJSONArray("selected")
    }
    fun creative(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,request:NexusWritingCreative.Request):AtomicFile{
        val root=File(c.noBackupFilesDir.canonicalFile,"nexus-writing-specialist-routes")
        require(root.canonicalFile==root&&(root.isDirectory||root.mkdirs()||root.isDirectory))
        val id=p.digest(JSONObject().put("producer",pin.sha).put("revision",pin.revision).put("project",project).put("request",request.wire()))
        return AtomicFile(File(root,id+".signed"))
    }
    fun retained(file:AtomicFile,pin:NexusPrivateReviewSource.Binding):JSONObject?=NexusPhoneReview.load(file)?.let{row->
        require(row.getString("schema")=="nexus.text-specialist-route-journal/1"&&row.getString("producer")==pin.sha&&row.getString("revision")==pin.revision)
        row.optJSONObject("route")?.also{check(it,pin)}
    }
    fun freeze(file:AtomicFile,pin:NexusPrivateReviewSource.Binding,legacy:Boolean,supply:()->JSONObject?):JSONObject?{
        NexusPhoneReview.load(file)?.let{row->
            require(row.getString("schema")=="nexus.text-specialist-route-journal/1"&&row.getString("producer")==pin.sha&&row.getString("revision")==pin.revision)
            return row.optJSONObject("route")?.also{check(it,pin)}
        }
        val route=if(legacy)null else supply()
        route?.let{check(it,pin)}
        NexusPhoneReview.save(file,JSONObject().put("schema","nexus.text-specialist-route-journal/1").put("producer",pin.sha)
            .put("revision",pin.revision).put("route",route?:JSONObject.NULL))
        return route
    }
    fun writingReceipt(route:JSONObject?,receipt:JSONObject){
        if(route==null)return
        val actual=receipt.getJSONObject("textSpecialistRouting")
        require(actual.getString("schema")=="asterion.executed-text-specialist-route/1"&&actual.getString("profile")=="E07"&&
            actual.getString("revision")==route.getString("revision")&&p.canonical(actual.getJSONArray("selected"))==p.canonical(route.getJSONArray("selected"))&&
            !actual.getBoolean("competenceVerified"))
        val planned=route.getJSONObject("heads");val readback=actual.getJSONObject("heads")
        require(planned.keys().asSequence().toSet()==readback.keys().asSequence().toSet())
        for(name in planned.keys()){
            val expected=planned.getJSONObject(name);val got=readback.getJSONObject(name)
            require(got.getString("schema")=="asterion.explicit-specialist-route/1"&&p.canonical(got.getJSONArray("active"))==p.canonical(expected.getJSONArray("selected"))&&
                got.getLong("activeParameterElements")==expected.getLong("activeParameterElements")&&got.getLong("totalParameterElements")==expected.getLong("totalParameterElements")&&
                !got.getBoolean("competenceVerified"));got.getBoolean("completedInvocationObserved")
        }
    }    fun creatorReceipt(route:JSONObject?,result:JSONObject){
        if(route==null)return
        val receipt=result.optJSONObject("textSpecialistExecution")
        check(receipt!=null&&receipt.optString("schema")=="asterion.creator-text-specialist-execution/1"&&receipt.optString("revision")==route.getString("revision")&&
            p.canonical(receipt.optJSONArray("selected"))==p.canonical(route.getJSONArray("selected"))&&receipt.optBoolean("allInvokedReceiptsChecked")&&
            receipt.opt("competenceVerified")==false){"E_INTEGRITY: Creator acquired specialist execution receipt differs"}
    }

}
