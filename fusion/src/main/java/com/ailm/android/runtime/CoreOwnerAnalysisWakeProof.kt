package com.ailm.android.runtime

/** Do not treat metadata/length readiness as proof that an owner file can
 * safely wake the same retained pass after native rejection. */
internal object CoreOwnerAnalysisWakeProof {
    fun permits(
        selected: CoreOwnerArtworkAnalysis.Selection,
        current: (CoreOwnerArtworkAnalysis.Selection) -> Boolean,
        verify: (CoreOwnerArtworkAnalysis.Ref, () -> Unit) -> Unit,
    ): Boolean {
        if (!current(selected)) return false
        return when (selected) {
            CoreOwnerArtworkAnalysis.Selection.Unselected -> true // Existing authorized fallback.
            CoreOwnerArtworkAnalysis.Selection.Held -> false
            is CoreOwnerArtworkAnalysis.Selection.Selected -> {
                fun requireCurrent() { check(current(selected)) { "Core Analysis selection or run changed." } }
                try {
                    requireCurrent()
                    verify(selected.ref, ::requireCurrent)
                    requireCurrent()
                    true
                } catch (_: Exception) {
                    false
                } catch (_: LinkageError) {
                    false
                }
            }
        }
    }
}
