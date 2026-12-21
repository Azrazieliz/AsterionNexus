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
        val savedUri:String?=null,
        val recordedAt:Long=0L,
        val downloadReceipt:Long?=null,
        val originalLocations:Set<Long> = emptySet(),
        val acquisitionPublication:Boolean=false
    )

    data class Read<T>(val rows:List<T>,val unavailable:Set<String>)

    /** One read pass, scoped by actual provider. Never publish a prefix of
     * a failed cursor: that prefix may include controls with incomplete state.
     * Keep cancellation visible to the foreground lifecycle owner. */
    class Sources {
        private val missing=linkedSetOf<String>()
        private var completed=0

        fun <T:Any> read(source:String,block:()->T):T?{
            if(Thread.currentThread().isInterrupted)throw InterruptedException()
            return try{
                val value=block()
                completed++
                value
            }catch(cancel:java.util.concurrent.CancellationException){throw cancel}
            catch(interrupted:InterruptedException){throw interrupted}
            catch(error:Exception){
                if(Thread.currentThread().isInterrupted)throw InterruptedException()
                missing+=source
                null
            }
        }

        fun <T> append(source:String,rows:MutableList<T>,block:()->Unit){
            val before=rows.size
            if(read(source,block)==null)rows.subList(before,rows.size).clear()
        }

        fun <T> finish(rows:List<T>):Read<T>{
            // A complete read outage must leave any previous history
            // read-only rather than replacing it with a fresh empty board.
            check(completed>0)
            return Read(rows,missing.toSet())
        }
    }

    class Snapshot<T> internal constructor(
        private val groups:Map<String,List<T>>,
        val storageActions:Int,
        val loaded:Boolean,
        val fresh:Boolean,
        val unavailable:Set<String> = emptySet(),
        private val lastFailed:T? = null
    ) {
        fun rows(filter:String):List<T> =
            if(filter=="Board"&&!fresh) emptyList() else groups[filter].orEmpty()

        // A failed refresh is not proof of zero work. Keep previous history read-only.
        fun count(filter:String):Int? = if(fresh) rows(filter).size else null
        fun recentFailed():T?=lastFailed.takeIf{fresh}
        fun failed():Snapshot<T> = Snapshot(groups,storageActions,loaded,false,unavailable)
    }

    fun <T> empty():Snapshot<T> = Snapshot(emptyMap(),0,false,false)

    fun <T> project(items:List<T>, status:(T)->Status):Snapshot<T> =
        project(Read(items,emptySet()),status)

    fun <T> project(source:Read<T>, status:(T)->Status):Snapshot<T> {
        val items=source.rows
        val records=items.map { it to status(it) }.distinctBy { it.second.key }
        val saved=records.mapNotNull { (_,row) ->
            row.savedUri?.takeIf { !row.storageStage && row.state=="DONE" && it.isNotBlank() }
        }.toHashSet()
        val completed=records.map{it.second}.filter{!it.storageStage&&it.state=="DONE"}
        val completedReceipts=completed.mapNotNull{it.downloadReceipt}.toSet()
        val countedLocations=completed.flatMapTo(mutableSetOf<Long>()){it.originalLocations}
        val recoveredReceipts=mutableSetOf<Long>()
        val groups=filters.associateWith { mutableListOf<T>() }
        var storageActions=0
        var lastFailure:Pair<T,Long>?=null
        for((item,row) in records) {
            // Suppress a duplicate completion, never a remaining cleanup obligation.
            if(row.storageStage && row.state=="DONE" && !row.hasAction &&
                row.savedUri!=null && row.savedUri in saved) continue
            groups.getValue("All").add(item)
            if(row.storageStage) {
                val receipt=row.downloadReceipt
                // Recover a completed transfer from its exact storage receipt
                // only when it is acquisition-owned and not already listed.
                if(row.state=="DONE"&&row.acquisitionPublication&&receipt!=null&&
                    row.originalLocations.isNotEmpty()&&receipt !in completedReceipts&&
                    row.originalLocations.none{it in countedLocations}&&recoveredReceipts.add(receipt)) {
                    countedLocations.addAll(row.originalLocations)
                    groups.getValue("Downloaded").add(item)
                }
                if(row.state!="DONE" || row.hasAction) {
                    groups.getValue("Needs action").add(item)
                    storageActions++
                }
                continue
            }
            if(row.state=="FAILED"&&(lastFailure==null||row.recordedAt>lastFailure.second))
                lastFailure=item to row.recordedAt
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
        return Snapshot(groups,storageActions,true,true,source.unavailable,lastFailure?.first)
    }
}
