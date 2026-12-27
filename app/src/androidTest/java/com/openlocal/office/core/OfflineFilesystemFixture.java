package com.openlocal.office.core;

import android.content.Context;
import java.lang.reflect.Field;
import java.util.UUID;

/** Process-only fixture for the existing offline receipt test. It cannot
 * replace a real installation or leave a fake session in durable storage. */
public final class OfflineFilesystemFixture {
    public static AutoCloseable open(Context context,String browser,String upload)throws Exception{
        synchronized(FgPermanentStorage.class){
            if(FgPermanentStorage.checked(context)!=null)throw new IllegalStateException("Fixture requires empty storage");
            String[] parts=FgTeraboxClient.sealCookie("nexus-offline-fixture-not-a-provider-session");
            FgPermanentStorage.Owner fixture=new FgPermanentStorage.Owner(browser,upload,"www.terabox.com",
                UUID.randomUUID().toString(),parts[0],parts[1],null,false,true,false,false);
            Field current=FgPermanentStorage.class.getDeclaredField("active");
            current.setAccessible(true);
            current.set(null,fixture);
            return ()->{
                synchronized(FgPermanentStorage.class){
                    if(current.get(null)!=fixture)throw new IllegalStateException("Fixture was superseded");
                    current.set(null,null);
                }
            };
        }
    }
}
