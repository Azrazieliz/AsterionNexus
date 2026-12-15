package com.asterion.nexus

/** Notification and source-count taps are the same view-only drill-down.
 * These are ledger groups, never operation, provider or account credentials. */
internal enum class NexusNoticeSource(val label:String,val ledger:String?){
    VIDEO("Videos","Video"),
    GALLERY("Galleries","Gallery"),
    PIXIV("Pixiv","Pixiv"),
    X("X images","X"),
    COMICS("Comics","Comic ZIP"),
    TORRENTS("Torrents","Torrents"),
    DIRECT("Direct originals","Direct original"),
    EPUB("Novel editions","EPUB"),
    NOVEL("Novel archives","Novel ZIP"),
    CLOUD("TeraBox downloads","TeraBox downloads"),
    UPLOADS("Saving to TeraBox",null);

    val filter get()="source:"+name
    val address get()="nexus-download:"+filter
    fun matches(source:String,storageStage:Boolean):Boolean=when(this){
        UPLOADS->storageStage
        VIDEO->!storageStage&&(source==ledger||source=="Video engine")
        else->!storageStage&&source==ledger
    }
    companion object{
        fun forFilter(filter:String)=entries.firstOrNull{it.filter==filter}
        fun forAddress(value:String?)=entries.firstOrNull{it.address==value}
        fun forLedger(ledger:String)=entries.firstOrNull{it.ledger==ledger}
    }
}
