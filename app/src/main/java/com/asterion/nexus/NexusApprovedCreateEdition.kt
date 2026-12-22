package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import kotlinx.coroutines.CancellationException

/** E08/E09 Create may reopen an already approved general edition only after
 * a Knowledge selection. A historical exact receiver is never substituted. */
internal object NexusApprovedCreateEdition {
    class Unavailable(message:String,cause:Throwable?=null):IllegalStateException(message,cause)

    fun open(c:Context,profile:String,selected:NexusPrivateReviewSource.Binding?,
             signal:CancellationSignal):NexusPrivateReviewSource.Binding {
        val name=when(profile){
            "E08"->"Identification"
            "E09"->"Creator"
            else->error("Unsupported Create destination.")
        }
        signal.throwIfCanceled()
        // The signed task checks the current general admission for this exact
        // receiver; an old launcher pin may not select a replacement edition.
        if(selected!=null){
            require(selected.kind=="integrated"&&selected.profile==profile)
            NexusIntegratedExecutables.ordinaryOpening(c,selected,signal)
            return selected
        }
        val approved=try{
            NexusIntegratedExecutables.reopenSavedGeneralEdition(c,profile,signal)
        }catch(stop:CancellationException){throw stop}
        catch(failure:Exception){
            signal.throwIfCanceled()
            throw Unavailable("The approved "+name+" edition could not be opened.",failure)
        }
        signal.throwIfCanceled()
        if(approved==null)throw Unavailable("No approved "+name+" edition is ready on this phone.")
        val exact=approved.binding
        require(!approved.candidate&&exact.kind=="integrated"&&exact.profile==profile)
        NexusIntegratedExecutables.ordinaryOpening(c,exact,signal)
        return exact
    }
}
