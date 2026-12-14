package com.ailm.android.runtime

/** A fresh instance identifies one publication, even if two reconciliations
 * have the same counts. Hash receipts alone do not establish live categories. */
internal class FusionTagPreparation private constructor(
    val message: String,
    val blocked: Boolean,
    private val required: Set<String>,
) {
    val generation = sequence.incrementAndGet()
    val ready: Boolean get() = required.isNotEmpty()

    fun verify(ids: Collection<String>) {
        check(ready) { message }
        val missing = required - ids.toSet()
        check(missing.isEmpty()) {
            "Missing ${missing.size} owner tags, including ${missing.first()}. Retry category preparation."
        }
    }

    // Check release coverage by stable IDs, not totals or an eager copy of
    // every live label/alias. Callers must pin one SQLite generation.
    fun verifyEach(present: (String) -> Boolean) {
        check(ready) { message }
        val missing = required.firstOrNull { !present(it) }
        check(missing == null) { "Missing owner tag $missing. Retry category preparation." }
    }

    fun republishBy(present: (String) -> Boolean) = verifiedBy(required, present)
    fun republish(live: Collection<String>) = verified(required, live)

    companion object {
        private val sequence = java.util.concurrent.atomic.AtomicLong()
        fun preparing(stage: String) = FusionTagPreparation(stage, false, emptySet())

        fun failed(stage: String, error: Throwable): FusionTagPreparation {
            val detail = error.message?.trim().orEmpty().ifBlank {
                error.javaClass.simpleName.ifBlank { "Category read failed" }
            }
            return FusionTagPreparation("$stage: $detail", true, emptySet())
        }

        fun verifiedBy(required: Set<String>, present: (String) -> Boolean): FusionTagPreparation {
            require(required.isNotEmpty()) { "The owner taxonomy has no definitions." }
            return FusionTagPreparation("Categories ready", false, required.toSet()).also { it.verifyEach(present) }
        }

        fun verified(required: Set<String>, live: Collection<String>): FusionTagPreparation {
            require(required.isNotEmpty()) { "The owner taxonomy has no definitions." }
            return FusionTagPreparation("Categories ready", false, required.toSet()).also { it.verify(live) }
        }
    }
}
