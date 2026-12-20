package com.azrael.pixivdumpsync

/** Android may start a new delivery while a stopped thread is still awaiting
 * a scheduler receipt. A new delivery never makes its predecessor current. */
internal class BootRestoreDeliveryFence {
    class Token

    private var current: Token? = null

    @Synchronized fun begin(): Token = Token().also { current = it }

    @Synchronized fun isCurrent(token: Token): Boolean = current === token

    @Synchronized fun stop() {
        current = null
    }

    /** Serialize only the submission, never the Android receipt wait. */
    @Synchronized fun <T> submit(token: Token, action: () -> T): T? =
        if (current === token) action() else null

    @Synchronized fun finish(token: Token, report: () -> Unit) {
        if (current !== token) return
        current = null
        report()
    }
}
