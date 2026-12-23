package com.asterion.nexus

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Durable document access plus bounded local lookup. These helpers confer no learning or publication authority.
 * For Suggestions, runInterruptible can interrupt a thread but
 * its parent still joins an uncooperative SQLite open or donor monitor.
 * Do not keep that worker in the UI job tree: a cancelled continuation
 * cannot publish a later result. Bound both running and queued reads.
 */
internal object NexusRetainedRead {
    data class Tree(val authority:String,val id:String,val reference:String)
    data class Document(val authority:String,val tree:String?,val id:String,val reference:String)
    internal fun admitted(owned:Boolean,direct:Boolean,trees:List<Tree>,document:Document,
                          child:(Tree,Document)->Boolean):Boolean{
        if(owned||direct)return true
        return trees.any{tree->
            tree.authority==document.authority&&tree.id==document.tree&&
                (tree.id==document.id||runCatching{child(tree,document)}.getOrDefault(false))
        }
    }
    /** A repair can recover an exact retained reference, or its already
     * recorded tree identity. An identically named substitute is not enough. */
    internal fun repairMatches(required:Document,selectedReference:String,selectedTree:Tree?):Boolean=
        selectedReference==required.reference||
            (selectedTree!=null&&required.tree!=null&&selectedTree.authority==required.authority&&
                selectedTree.id==required.tree)
    private fun document(uri:Uri):Document=Document(
        uri.authority.orEmpty(),runCatching{DocumentsContract.getTreeDocumentId(uri)}.getOrNull(),
        runCatching{DocumentsContract.getDocumentId(uri)}.getOrDefault(""),uri.toString())
    fun repairMatches(required:Uri,selected:Uri,treeSelection:Boolean):Boolean{
        if(required.scheme!="content"||selected.scheme!="content")return false
        val tree=if(treeSelection)runCatching{
            require(DocumentsContract.isTreeUri(selected))
            val authority=checkNotNull(selected.authority)
            val root=DocumentsContract.getTreeDocumentId(selected)
            require(DocumentsContract.buildTreeDocumentUri(authority,root)==selected)
            Tree(authority,root,selected.toString())
        }.getOrNull()?:return false else null
        return repairMatches(document(required),selected.toString(),tree)
    }
    fun has(c:Context,uri:Uri):Boolean{
        if(uri.scheme!="content")return false
        val owned=runCatching{c.packageManager.resolveContentProvider(uri.authority.orEmpty(),0)?.packageName==c.packageName}.getOrDefault(false)
        val permissions=c.contentResolver.persistedUriPermissions.filter{it.isReadPermission}
        val direct=permissions.any{it.uri==uri}
        if(owned||direct)return true
        return runCatching{
            if(!DocumentsContract.isTreeUri(uri)||!DocumentsContract.isDocumentUri(c,uri))return false
            val document=Document(uri.authority?:return false,DocumentsContract.getTreeDocumentId(uri),
                DocumentsContract.getDocumentId(uri),uri.toString())
            val trees=permissions.mapNotNull{permission->runCatching{
                val grant=permission.uri
                if(!DocumentsContract.isTreeUri(grant))null else
                    Tree(grant.authority?:return@runCatching null,DocumentsContract.getTreeDocumentId(grant),grant.toString())
            }.getOrNull()}
            admitted(false,false,trees,document){tree,doc->
                val root=DocumentsContract.buildDocumentUriUsingTree(Uri.parse(tree.reference),tree.id)
                DocumentsContract.isChildDocument(c.contentResolver,root,Uri.parse(doc.reference))
            }
        }.getOrDefault(false)
    }
    fun retain(c:Context,uri:Uri){
        require(uri.scheme=="content"){"A durable Android document reference is required"}
        if(!has(c,uri))c.contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)
        require(has(c,uri)){"Read access could not be retained; choose a persistent document provider"}
    }

    /** Detached, bounded execution for read-only Suggestions lookups. */
    private val pool=ThreadPoolExecutor(2,2,20,TimeUnit.SECONDS,ArrayBlockingQueue<Runnable>(2),
        java.util.concurrent.ThreadFactory { work ->
            Thread(work,"Nexus retained lookup").apply{isDaemon=true}
        }).apply{allowCoreThreadTimeOut(true)}

    // A donor blocked on its old database cannot occupy the reserved
    // worker used by the retained-only recommendation fallback.
    private val fastPool=ThreadPoolExecutor(1,1,20,TimeUnit.SECONDS,ArrayBlockingQueue<Runnable>(1),
        java.util.concurrent.ThreadFactory{work->
            Thread(work,"Nexus retained local recommendations").apply{isDaemon=true}
        }).apply{allowCoreThreadTimeOut(true)}

    suspend fun <T:Any> await(timeoutMs:Long,stop:()->Unit={},fast:Boolean=false,read:()->T):T?=
        withTimeoutOrNull(timeoutMs){
            val executor=if(fast)fastPool else pool
            suspendCancellableCoroutine<T>{receiver->
                val task=FutureTask<Unit>({
                    val answer=runCatching(read)
                    if(receiver.isActive)receiver.resumeWith(answer)
                },Unit)
                receiver.invokeOnCancellation {
                    task.cancel(true)
                    executor.remove(task)
                    stop()
                }
                if(receiver.isActive)try{
                    executor.execute(task)
                    if(task.isCancelled)executor.remove(task)
                }catch(e:RejectedExecutionException){
                    receiver.resumeWith(Result.failure(e))
                }
            }
        }
}
