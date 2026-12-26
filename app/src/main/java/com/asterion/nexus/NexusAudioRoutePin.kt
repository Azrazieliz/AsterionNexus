package com.asterion.nexus

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File

/** A changing amount of free device memory must not silently change a
 * resumed audio work's learned route, score decisions or waveform seed.
 * The route is selected once against the actual immutable source revision. */
internal object NexusAudioRoutePin {
    private val p=NexusCorpusProtocol
    const val POLICY="asterion.audio-specialist-route/1"
    @Synchronized fun retain(c:Context,profile:String,basis:String,revision:String,offered:JSONObject?):JSONObject?{
        require(profile in setOf("E05","E06")&&p.sha.matches(basis)&&p.sha.matches(revision))
        val root=File(c.noBackupFilesDir.canonicalFile,"audio-specialist-routes")
        require(root.canonicalFile==root&&(root.isDirectory||root.mkdirs()||root.isDirectory))
        val file=AtomicFile(File(root,p.digest("$profile/$basis/$revision")+".json"))
        val previous=NexusPhoneReview.load(file)
        if(previous!=null){
            require(previous.getString("basis")==basis&&previous.getString("profile")==profile&&previous.getString("revision")==revision)
            val plan=previous.getJSONObject("route")
            require(previous.getString("digest")==p.digest(plan))
            return checked(plan,revision)
        }
        if(offered==null)return null
        val plan=checked(offered,revision)
        NexusPhoneReview.save(file,JSONObject().put("basis",basis).put("profile",profile).put("revision",revision)
            .put("route",plan).put("digest",p.digest(plan)))
        return plan
    }
    private fun checked(plan:JSONObject,revision:String):JSONObject{
        require(plan.getString("policy")==POLICY&&plan.getString("revision")==revision&&!plan.getBoolean("competenceVerified"))
        require(plan.getJSONObject("heads").length()>0)
        return p.copy(plan)
    }
}
