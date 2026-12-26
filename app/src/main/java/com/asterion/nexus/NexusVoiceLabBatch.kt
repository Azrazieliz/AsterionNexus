package com.asterion.nexus

/** Bounded working bank, not a population ceiling. An independently tested
 * round consumes its selected roots, then a later round scans remaining roots. */
internal class NexusVoiceLabBatch<T>(private val slots:Int,private val identity:(T)->String,private val priority:Comparator<T>){
    init{require(slots>0)}
    private val rows=mutableListOf<T>()
    var remaining=false
        private set
    fun consider(row:T){
        if(rows.any{identity(it)==identity(row)})return
        rows.add(row);rows.sortWith(priority)
        if(rows.size>slots){rows.removeAt(rows.lastIndex);remaining=true}
    }
    fun selected():List<T> = rows.toList()
}
