package com.asterion.nexus;

import android.content.Context;
import android.net.Uri;
import java.io.IOException;

/** Resolve the selected local registry identity even if its physical bytes
 * are missing. A recovery selection is not a provider read grant. */
final class NexusSelectedLocalRecovery {
    private NexusSelectedLocalRecovery(){}

    static NexusRegistry.Item select(Context context,Uri selected,String legacySha,String expectedKey)throws IOException{
        NexusRegistry registry=new NexusRegistry(context);
        NexusRegistry.Item item;
        if(selected==null){
            item=registry.uniqueRecoveryLocation(legacySha);
        }else{
            if(!"content".equals(selected.getScheme())||!NexusArchiveOperation.available(context,selected)||
                    selected.getFragment()!=null)throw new IOException("Open the exact Library location first");
            String sha=selected.getLastPathSegment();
            if(sha==null||!sha.matches("[0-9a-f]{64}")||legacySha!=null&&!legacySha.equals(sha))
                throw new IOException("The recorded original changed");
            if(NexusLibraryProvider.retainedPin(context,selected))
                throw new IOException("To restore a TeraBox pin, use Local storage and cloud copy");
            String id=selected.getQueryParameter("location");
            if(id==null){
                if(!selected.equals(NexusLibraryProvider.uriFor(context,sha)))
                    throw new IOException("Open the exact Library location first");
                item=registry.uniqueRecoveryLocation(sha);
            }else{
                if(!id.matches("[1-9][0-9]{0,18}")||selected.getQueryParameters("location").size()!=1)
                    throw new IOException("Invalid Library location");
                try{item=registry.findLocation(Long.parseLong(id),sha);}
                catch(NumberFormatException e){throw new IOException("Invalid Library location",e);}
                if(item==null||(!selected.equals(NexusLibraryProvider.uriForItem(context,item))&&
                        !selected.equals(NexusLibraryProvider.uriForLocalReceipt(context,item))))
                    throw new IOException("The exact Library location is no longer recorded");
            }
        }
        if("cloud-verified".equals(item.sourceKind))
            throw new IOException("To restore a TeraBox copy, use Local storage and cloud copy");
        if(expectedKey!=null&&!expectedKey.equals(item.registeredSelectionKey()))
            throw new IOException("The selected Library file changed. Reopen its exact location");
        registry.requireLocalRecoveryRow(item);
        return item;
    }
}
