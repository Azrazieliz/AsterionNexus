package com.asterion.nexus

import android.net.Uri
import com.openlocal.office.core.FgTeraboxDocumentsProvider

/** No provider queries. Validate the source chooser's concrete page edges. */
object NexusSourceTreePageFixture {
    fun verify(){
        val tree=Uri.parse("content://device.example/tree/root")
        val first=NexusSourceTreePage(tree,"connection-1","root")
        val second=first.next()
        check(second.offset==NexusDeviceSpan.PAGE&&second.number==2&&second.previous()==first)
        check(runCatching{first.previous()}.isFailure)
        check(first!=first.copy(epoch="connection-2"))
        val cloud=first.copy(tree=Uri.parse("content://${FgTeraboxDocumentsProvider.AUTHORITY}/tree/root"))
        check(cloud.next().offset==100)
        check(!cloud.copy(offset=9999900).canAdvance)
        check(runCatching{cloud.copy(offset=80)}.isFailure)
        val row=DeviceChild("child","book.pdf","application/pdf",3,1,tree)
        check(NexusSourceTreePage.sameChild(row,row.copy()))
        for(changed in listOf(row.copy(id="other"),row.copy(name="title"),row.copy(size=4),
            row.copy(modified=0),row.copy(uri=cloud.tree),row.copy(mime="text/plain"))){
            check(!NexusSourceTreePage.sameChild(row,changed))
        }
    }
}
