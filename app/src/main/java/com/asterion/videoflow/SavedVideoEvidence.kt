package com.asterion.videoflow

import android.content.Context
import android.net.Uri
import com.asterion.nexus.NexusLibraryProvider
import com.asterion.nexus.NexusRegistry
import com.asterion.nexus.NexusSavedOriginal

/** Distinguish a retained receipt from current storage access. No video
 * publisher request, TeraBox byte stream or upload repair on a history read. */
internal enum class SavedVideoEvidence {
    ON_DEVICE, CLOUD_RECEIPT, PENDING, UNAVAILABLE, MISSING;

    companion object {
        private data class Owner(val request:String?,val scope:String?,val location:Long,
                                 val name:String?,val destination:String?,val folder:Long,val browser:String?,val exact:Boolean)

        fun inspect(app:Context,db:VideoDb,id:Long,url:String,lease:Long,saved:String?):SavedVideoEvidence=
            valueOf(selection(app,db,id,url,lease,saved).state.name)

        fun selection(app:Context,db:VideoDb,id:Long,url:String,lease:Long,saved:String?,
                      preferLocal:Boolean=true):NexusSavedOriginal.Evidence{
            if(saved.isNullOrBlank())return NexusSavedOriginal.unavailable
            if(saved.startsWith("terabox-pending:"))return NexusSavedOriginal.Evidence(NexusSavedOriginal.State.PENDING)
            return try{
                val uri=Uri.parse(saved)
                if(uri.scheme=="content"&&uri.authority==app.packageName+".library")nexus(app,db,id,url,lease,uri,preferLocal)
                else NexusSavedOriginal.device(app,uri)
            }catch(cancel:java.util.concurrent.CancellationException){throw cancel}
            catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(_:Exception){NexusSavedOriginal.unavailable}
        }

        private fun nexus(app:Context,db:VideoDb,id:Long,url:String,lease:Long,uri:Uri,
                          preferLocal:Boolean):NexusSavedOriginal.Evidence{
            val unavailable=NexusSavedOriginal.unavailable
            val sha=uri.lastPathSegment?:return unavailable
            if(uri!=NexusLibraryProvider.uriFor(app,sha))return unavailable
            val owner=db.readableDatabase.rawQuery("""SELECT publication_request,publication_scope,publication_location,
                    publication_name,publication_destination,publication_folder_id,publication_browser,publication_exact FROM videos
                    WHERE id=? AND url=? AND lease=? AND state='done' AND saved_uri=?""",
                arrayOf(id.toString(),url,lease.toString(),uri.toString())).use{c->
                if(!c.moveToFirst())return unavailable
                Owner(c.getString(0),c.getString(1),c.getLong(2),c.getString(3),c.getString(4),c.getLong(5),c.getString(6),c.getInt(7)==1)
            }
            val registry=NexusRegistry(app)
            val destination=owner.destination?.takeIf{it.isNotBlank()}
            val folder=owner.folder.takeIf{it>0}
            if(folder!=null&&destination==null)return unavailable
            val scope=owner.scope?.takeIf{it.isNotBlank()}
            val item=if(owner.request!=null){
                if(scope==null||owner.location<=0L||owner.name==null||destination==null||folder==null)return unavailable
                registry.findSourceIdentity(VideoPublication.KIND,scope,owner.request)?.takeIf{
                    it.locationId==owner.location&&it.displayName==owner.name
                }
            }else{
                registry.findSourceIdentity("downloader/videos","device",url)?.takeIf{
                    (owner.location==0L||it.locationId==owner.location)&&(owner.name==null||it.displayName==owner.name)
                }
            }
            // Unscoped legacy rows use the *sole* original obligation if
            // there is one. Not today's account, arbitrary retained same-SHA
            // eviction, or the latest of two matching published objects.
            return NexusSavedOriginal.registered(app,registry,item,sha,null,
                NexusSavedOriginal.Reservation(scope,"videos",destination,folder,
                    sharedVideoLocation=owner.location.takeIf{owner.exact},browserScope=owner.browser),preferLocal)
        }
    }
}
