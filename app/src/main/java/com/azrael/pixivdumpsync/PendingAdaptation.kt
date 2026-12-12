package com.azrael.pixivdumpsync

/** For unverified registrations only. Use the existing durable status field
 * with a reserved local marker; ordinary transport failures cannot set it.
 * A stopped source remains registered, disabled and explicitly retryable. */
internal object PendingAdaptation {
    const val STOPPED = "nexus:pending-adaptation:stopped"
    fun stopped(site:IndexedSource):Boolean =
        site.adapter==AdaptiveProviderActions.PENDING && site.error==STOPPED

    private val transient = setOf("Adaptation pending","Discovering publisher structure",
        "Checking saved provider procedure","Testing publisher media","Saving verified download procedure")

    fun label(site:IndexedSource,running:Boolean,enabled:Boolean,safe:(String?)->String):String {
        val phase=site.error?.trim()
        return when {
            stopped(site) -> "Adaptation stopped · Retry to resume"
            !enabled -> "Downloads paused · resume to continue indexing"
            running -> if(phase in transient && phase!="Adaptation pending")
                "Adapting · "+safe(phase) else "Adapting · checking registration"
            phase.isNullOrEmpty() || phase=="Adaptation pending" -> "Not running · Retry adaptation"
            phase in transient -> "Indexing interrupted · Retry adaptation"
            else -> safe(phase)
        }
    }
}
