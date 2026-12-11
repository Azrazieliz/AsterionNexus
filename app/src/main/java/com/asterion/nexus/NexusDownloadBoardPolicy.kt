package com.asterion.nexus

/** One bounded, durable queue read supplies the board and every drill-down.
 * Full historical ledger totals are separate; they are not card counts. */
internal object NexusDownloadBoardPolicy {
    val filters = listOf("Board", "Active", "Downloaded", "Failed", "Queued", "Needs action", "All")

    fun isBoardRow(downloading:Boolean,storageStage:Boolean):Boolean=downloading&&!storageStage

    data class Status(
        val key:String,
        val state:String,
        val downloading:Boolean=false,
        val storageStage:Boolean=false,
        val hasAction:Boolean=false,
        val savedUri:String?=null
    )

    class Snapshot<T> internal constructor(
        private val groups:Map<String,List<T>>,
        val storageActions:Int,
        val loaded:Boolean,
        val fresh:Boolean
    ) {
        fun rows(filter:String):List<T> =
            if(filter=="Board"&&!fresh) emptyList() else groups[filter].orEmpty()

        // A failed refresh is not proof of zero work. Keep previous history read-only.
        fun count(filter:String):Int? = if(fresh) rows(filter).size else null
        fun failed():Snapshot<T> = Snapshot(groups,storageActions,loaded,false)
    }

    fun <T> empty():Snapshot<T> = Snapshot(emptyMap(),0,false,false)

    fun <T> project(items:List<T>, status:(T)->Status):Snapshot<T> {
        val records=items.map { it to status(it) }.distinctBy { it.second.key }
        val saved=records.mapNotNull { (_,row) ->
            row.savedUri?.takeIf { !row.storageStage && row.state=="DONE" && it.isNotBlank() }
        }.toHashSet()
        val groups=filters.associateWith { mutableListOf<T>() }
        var storageActions=0
        for((item,row) in records) {
            // Suppress a duplicate completion, never a remaining cleanup obligation.
            if(row.storageStage && row.state=="DONE" && !row.hasAction &&
                row.savedUri!=null && row.savedUri in saved) continue
            groups.getValue("All").add(item)
            if(row.storageStage) {
                if(row.state!="DONE" || row.hasAction) {
                    groups.getValue("Needs action").add(item)
                    storageActions++
                }
                continue
            }
            val group=when(row.state) {
                "ACTIVE" -> {
                    if(isBoardRow(row.downloading,row.storageStage)) groups.getValue("Board").add(item)
                    "Active"
                }
                "DONE" -> "Downloaded"
                "FAILED" -> "Failed"
                "QUEUED" -> "Queued"
                "HELD","PAUSED" -> "Needs action"
                else -> continue
            }
            groups.getValue(group).add(item)
        }
        return Snapshot(groups,storageActions,true,true)
    }
}
