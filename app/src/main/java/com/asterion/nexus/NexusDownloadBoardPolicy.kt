package com.asterion.nexus

/** The board represents actual transfers, not publication or preparation work. */
internal object NexusDownloadBoardPolicy {
    fun isBoardRow(downloading:Boolean,storageStage:Boolean):Boolean=downloading&&!storageStage
}
