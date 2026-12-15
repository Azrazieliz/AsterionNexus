package com.asterion.nexus

/** Keep transient device refusals distinct from a failed signature or an
 * immutable model limit. Do not print a provider URI or a raw JNI exception. */
internal object NexusAudioReadiness {
    fun advice(error:Exception):String? {
        var next:Throwable?=error
        repeat(12) {
            val cause=next?:return@repeat
            if(cause is NexusAudioStudySheet.Changed)
                return "The sheet changed after preview. Check it again before selecting the signed recordings."
            if(cause is NexusCreatorSpans.StorageUnavailable)return cause.message
            if(cause is android.database.sqlite.SQLiteFullException||
                cause is android.system.ErrnoException&&cause.errno==android.system.OsConstants.ENOSPC)
                return "Private storage is full. Free space, then reopen the same inputs."
            next=cause.cause
        }
        return when(NexusResidentBudget.journalRefusal(error)){
            NexusResidentBudget.Refusal.HEAT->"Let the phone cool, then resume with the same inputs."
            NexusResidentBudget.Refusal.POWER->"Connect power, then resume with the same inputs."
            NexusResidentBudget.Refusal.MEMORY->"Not enough working memory. Close other tasks and retry with the same inputs."
            NexusResidentBudget.Refusal.BUSY->"Another task is using this workspace. Wait for it to finish, then resume."
            NexusResidentBudget.Refusal.CANCELLED->"Stopped. Reopen with the same inputs to resume."
            NexusResidentBudget.Refusal.UNAVAILABLE->"This operation is unavailable in the current native runtime."
            else->null
        }
    }
}
