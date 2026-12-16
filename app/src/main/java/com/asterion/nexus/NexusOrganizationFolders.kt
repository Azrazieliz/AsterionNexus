package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import com.asterion.nexus.NexusCloudTreeActions.literal
import com.azrael.pixivdumpsync.AppPower
import com.openlocal.office.core.FgTeraboxClient
import java.util.concurrent.Executors

/** Existing folders only. Unlike the upload picker, browsing organisation
 * folders must not require a publication grant or offer a create/upload action. */
internal object NexusOrganizationFolders {
    private val worker=Executors.newSingleThreadExecutor()
    internal data class Folder(val account:String,val path:String,val id:Long){
        fun matches(scope:String,address:String,objectId:Long):Boolean =
            account.isNotBlank()&&account==scope&&path==address&&path.startsWith("/")&&
                path.length>1&&path==path.trim()&&id>0&&id==objectId
    }
    private data class Page(val folder:Folder,val number:Int=1)

    fun choose(a:Activity,scope:String,title:String,selected:(Folder)->Unit){
        val app=a.applicationContext
        val power=AppPower.ticket(app)
        browse(a,title,listOf(Page(Folder(scope,"/",0L))),power,selected)
    }

    private fun browse(a:Activity,title:String,trail:List<Page>,power:AppPower.Ticket,selected:(Folder)->Unit){
        val (folder,number)=trail.last()
        val (account,path,id)=folder
        val app=a.applicationContext
        val busy=AlertDialog.Builder(a).setTitle(title).setMessage("Opening TeraBox folders…")
            .setNegativeButton("Cancel",null).show()
        val future=worker.submit{
            val result=runCatching{
                fun current(){
                    check(!Thread.currentThread().isInterrupted&&AppPower.current(app,power))
                }
                current()
                val client=FgTeraboxClient.forScope(app,account)
                fun checkParent(){
                    current()
                    check(client.directoryIdentity(account,path)==id)
                    client.requireScope(account)
                    current()
                }
                checkParent()
                val rows=client.refreshDirectoryPage(path,number)
                checkParent()
                NexusCloudPickerPage.read(path,rows,FgTeraboxClient.pageSize())
            }
            a.runOnUiThread{
                if(!busy.isShowing||a.isDestroyed||a.isFinishing)return@runOnUiThread
                busy.dismiss()
                val page=result.getOrNull()
                if(page==null||!AppPower.current(app,power)){
                    val reason=when{
                        !AppPower.current(app,power)->"Resume Nexus and choose the folder again."
                        (result.exceptionOrNull() as? FgTeraboxClient.MetadataFailure)?.sessionExpired==true->
                            "Reconnect this account in TeraBox, then choose the folder again."
                        else->"TeraBox could not confirm this folder. Check the connection or choose it again."
                    }
                    AlertDialog.Builder(a).setTitle(title).setMessage(reason).setPositiveButton("Close",null).show()
                    return@runOnUiThread
                }
                fun open(next:List<Page>)=browse(a,title,next,power,selected)
                fun pageAt(n:Int)=open(trail.dropLast(1)+Page(folder,n))
                val controls=mutableListOf<Pair<String,()->Unit>>()
                if(folder.matches(account,path,id))controls.add("Use this folder" to {selected(folder)})
                if(trail.size>1)controls.add("Parent folder" to {open(trail.dropLast(1))})
                if(number>1)controls.add("Previous page" to {pageAt(number-1)})
                if(page.full&&number<100000)controls.add("Next page" to {pageAt(number+1)})
                for((child,childId) in page.folders){
                    controls.add("Folder · "+literal(child.substringAfterLast('/')) to {
                        open(trail+Page(Folder(account,child,childId)))
                    })
                }
                val header=title+"\n"+literal(path)+(if(number>1)" · Page $number" else "")
                val dialog=AlertDialog.Builder(a).setTitle(header).setNegativeButton("Cancel",null)
                if(controls.isEmpty())dialog.setMessage("Create a dedicated TeraBox folder first.")
                else dialog.setItems(controls.map{it.first}.toTypedArray()){_,i->
                    if(AppPower.current(app,power))controls[i].second()
                    else android.widget.Toast.makeText(a,"Nexus power changed. Choose again.",android.widget.Toast.LENGTH_SHORT).show()
                }
                dialog.show()
            }
        }
        busy.setOnCancelListener{future.cancel(true)}
        busy.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener{busy.cancel()}
    }
}
