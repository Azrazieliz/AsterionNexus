package com.asterion.nexus

import android.content.Context
import org.asterion.runtime.NativeAcceleration
import org.asterion.runtime.NexusCorpusClient

/** Application-owned bridge to the actual shared runtime. The runtime
 * selects and admits its own compute resources; Nexus supplies the installed
 * native library directory and private cache through the upstream API.
 * The historical workspace owns native handles on its private worker and
 * does not expose a handle-closed callback. Its one shared Library client
 * therefore belongs to the application process, not to an Activity that
 * can be destroyed before its queued native close has completed.
 */
internal object NexusNativeHost {
    private var initialized = false
    private var workspaceClient: NexusCorpusClient? = null

    @Synchronized fun initialize(context: Context) {
        if (!initialized) {
            NativeAcceleration.initialize(context.applicationContext)
            initialized = true
        }
    }

    @Synchronized fun workspaceLibrary(context: Context): NexusCorpusClient {
        initialize(context)
        workspaceClient?.let { return it }
        val client = NexusCorpusClient.embedded(context.applicationContext)
        try {
            client.capabilities()
            workspaceClient = client
            return client
        } catch (failure: Throwable) {
            client.close()
            throw failure
        }
    }
}
