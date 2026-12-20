package com.asterion.nexus

import org.json.JSONObject

/** Scheduling is not approval to train. Preserve the announced term of
 * old signed campaigns. Newly and explicitly started campaigns may keep
 * their checkpoints until finished or stopped; each source, construction
 * permit, comparison and numerical slice keeps its own live authorization. */
internal object NexusCampaignTiming {
    const val LEGACY="nexus.improvement-campaign/1"
    const val CURRENT="nexus.improvement-campaign/2"
    private const val LEGACY_WEEK=7L*24*60*60*1000
    private const val TERMINATION="stop-or-completion"

    fun newState(created:Long):JSONObject{
        require(created>0)
        return JSONObject().put("schema",CURRENT).put("created",created).put("termination",TERMINATION)
    }

    fun orchestrationWindow(row:JSONObject):LongRange{
        val created=when(val value=row.get("created")){
            is Long->value
            is Int->value.toLong()
            else->error("Invalid signed campaign creation time")
        }
        require(created>0)
        val end=when(row.get("schema")){
            LEGACY->{
                require(!row.has("termination"))
                Math.addExact(created,LEGACY_WEEK)
            }
            CURRENT->{
                require(row.get("termination")==TERMINATION)
                Long.MAX_VALUE
            }
            else->error("Unsupported signed campaign")
        }
        return created..end
    }
}
