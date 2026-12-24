package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal

/** An actual complete E03 GLB becomes an ordinary Library original. The
 * immutable native result receipt remains in Results for provenance. */
internal object NexusGeometryLibrary {
    private const val KIND="nexus-geometry"
    @Synchronized fun publish(c:Context,saved:NexusIntegratedResults.Saved,signal:CancellationSignal):NexusRegistry.Item {
        require(saved.profile=="E03"&&saved.mime==NexusGeometryRetained.MIME&&saved.file==NexusGeometryRetained.FILE)
        val (exact,file)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,saved))
        require(exact==saved)
        NexusIntegratedResults.verify(file,saved,signal)
        NexusGeometryRetained.checkGlb(file,saved.bytes,signal::throwIfCanceled)
        NexusIntegratedResults.geometryState(c,saved,signal)
        val registry=NexusRegistry(c)
        val key="geometry/1/"+saved.locator+"/"+saved.sha
        val item=registry.findSourceIdentity(KIND,"device",key)?:file.inputStream().use{
            registry.ingest(it,"Model-"+saved.sha.take(12)+".glb",NexusGeometryRetained.MIME,
                KIND,"device",key,saved.bytes,saved.sha)
        }
        require(item.sha256==saved.sha&&item.length==saved.bytes&&item.mime==saved.mime&&registry.verifyOriginal(item))
        signal.throwIfCanceled()
        NexusCloudPublication.enqueueIfConnected(c,item)
        return item
    }
}
