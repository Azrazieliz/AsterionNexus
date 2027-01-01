package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import java.io.File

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
        require(item.sha256==saved.sha&&item.length==saved.bytes&&item.mime==saved.mime&&registry.retainedOutput(item))
        signal.throwIfCanceled()
        NexusCloudPublication.enqueueIfConnected(c,item)
        return item
    }

    /** Existing E03 native motion and material revisions already reopen their
     * exact output. Admit those verified bytes to ordinary Gallery, using a
     * separate durable source identity and preserving their predecessor. */
    @Synchronized fun publishRevision(c:Context,file:File,sha:String,bytes:Long,kind:String,identity:String,signal:CancellationSignal):NexusRegistry.Item {
        require(kind in setOf("motion","surface")&&NexusCorpusProtocol.sha.matches(sha)&&identity.isNotBlank())
        NexusGeometryRetained.checkGlb(file,bytes,signal::throwIfCanceled)
        val key=revisionIdentity(kind,identity,sha)
        val registry=NexusRegistry(c)
        val item=registry.findSourceIdentity(KIND,"device",key)?:file.inputStream().use{
            registry.ingest(it,"Model-$kind-"+sha.take(12)+".glb",NexusGeometryRetained.MIME,KIND,"device",key,bytes,sha)
        }
        require(item.sha256==sha&&item.length==bytes&&item.mime==NexusGeometryRetained.MIME&&registry.retainedOutput(item))
        signal.throwIfCanceled()
        NexusCloudPublication.enqueueIfConnected(c,item)
        return item
    }
    private fun revisionIdentity(kind:String,identity:String,sha:String)="geometry-$kind/1/"+identity+"/"+sha
}
