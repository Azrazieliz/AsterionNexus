package com.openlocal.office.core;

import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.io.IOException;
import java.util.Objects;

/** Bind only provider-issued integer subjects in a successful login reply.
 * A label, directory, file ID, quota, shared object or email is not account proof.
 * Distinct identifier namespaces are never compared as if interchangeable. */
final class FgProviderAccountProof {
    private static final String[] FIELDS={"uk","uid","user_id"};
    private FgProviderAccountProof(){}

    static String subject(JSONObject login)throws IOException{
        if(login==null||!"0".equals(String.valueOf(login.opt("errno"))))
            throw new IOException("Account verification unavailable");
        JSONObject data=login.optJSONObject("data");
        StringBuilder identifiers=new StringBuilder();
        for(String key:FIELDS){
            String a=number(login,key);
            String b=number(data,key);
            if(a!=null&&b!=null&&!a.equals(b))throw new IOException("Account verification is ambiguous");
            String id=a!=null?a:b;
            if(id!=null)identifiers.append(key).append(':').append(id).append(';');
        }
        if(identifiers.length()==0)return null;
        try{
            byte[] bytes=MessageDigest.getInstance("SHA-256").digest(
                ("terabox.com/account/v1/"+identifiers).getBytes(StandardCharsets.UTF_8));
            StringBuilder result=new StringBuilder(64);
            for(byte b:bytes){
                result.append(Character.forDigit((b>>>4)&15,16));
                result.append(Character.forDigit(b&15,16));
            }
            return result.toString();
        }catch(java.security.NoSuchAlgorithmException impossible){throw new IOException("Account verification unavailable");}
    }
    private static String number(JSONObject object,String key)throws IOException{
        if(object==null||!object.has(key)||object.isNull(key))return null;
        Object raw=object.opt(key);
        if(!(raw instanceof Integer||raw instanceof Long||raw instanceof String)||
            !raw.toString().matches("[1-9][0-9]{0,19}"))
            throw new IOException("Account verification is incomplete");
        return raw.toString();
    }
    static boolean same(boolean exact,String stored,String authenticated){
        if(stored!=null&&authenticated!=null&&!Objects.equals(stored,authenticated))return false;
        return exact||(stored!=null&&stored.matches("[0-9a-f]{64}")&&stored.equals(authenticated));
    }
}
