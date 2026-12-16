package com.openlocal.office.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** An Android tree URI names a folder, not the current connection to it.
 * Keys are internal metadata identities, never grants or content receipts. */
final class FgSearchGrant {
    private FgSearchGrant(){}
    static String prefix(String tree){return "saf:v2:"+digest(tree)+":";}
    static String key(String tree,long persistedAt,String epoch){
        if(tree==null||tree.isEmpty()||epoch==null||epoch.isEmpty()||persistedAt<0)
            throw new IllegalArgumentException("Unconfirmed device folder connection");
        return prefix(tree)+digest(persistedAt+":"+epoch);
    }
    private static String digest(String value){
        try{
            byte[] bytes=MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result=new StringBuilder(64);
            for(byte b:bytes){
                result.append(Character.forDigit((b>>>4)&15,16));
                result.append(Character.forDigit(b&15,16));
            }
            return result.toString();
        }catch(NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
    }
}
