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

    static final class Observation {
        private final String[] ids;
        Observation(String[] values){ids=values.clone();}

        private String digest(int mask)throws IOException{
            StringBuilder identifiers=new StringBuilder();
            for(int i=0;i<FIELDS.length;i++)if(ids[i]!=null&&(mask&(1<<i))!=0)
                identifiers.append(FIELDS[i]).append(':').append(ids[i]).append(';');
            if(identifiers.length()==0)return null;
            try{
                byte[] bytes=MessageDigest.getInstance("SHA-256").digest(
                    ("terabox.com/account/v1/"+identifiers).getBytes(StandardCharsets.UTF_8));
                StringBuilder hex=new StringBuilder(64);
                for(byte b:bytes){
                    hex.append(Character.forDigit((b>>>4)&15,16));
                    hex.append(Character.forDigit(b&15,16));
                }
                return hex.toString();
            }catch(java.security.NoSuchAlgorithmException impossible){
                throw new IOException("Account verification unavailable");
            }
        }

        String subject()throws IOException{return digest((1<<FIELDS.length)-1);}

        /** v1 is a commitment to ALL the originally observed fields.
         * Additional fields do not invalidate it: only use a subset which
         * recreates that whole prior commitment, never a guess about it. */
        boolean includes(String prior)throws IOException{
            if(prior==null||!prior.matches("[0-9a-f]{64}"))return false;
            for(int mask=1;mask<(1<<FIELDS.length);mask++)
                if(prior.equals(digest(mask)))return true;
            return false;
        }

        /** For two authenticated observations of the admitted account, one
         * equal stable namespace is proof, but any explicit contradiction
         * vetoes it. Missing fields are not matches or contradictions. */
        boolean sameAccount(Observation other){
            boolean shared=false;
            for(int i=0;i<FIELDS.length;i++)if(ids[i]!=null&&other.ids[i]!=null){
                if(!ids[i].equals(other.ids[i]))return false;
                shared=true;
            }
            return shared;
        }

        boolean contradicts(Observation other){
            for(int i=0;i<FIELDS.length;i++)if(ids[i]!=null&&other.ids[i]!=null&&!ids[i].equals(other.ids[i]))return true;
            return false;
        }
    }

    static Observation observe(JSONObject login)throws IOException{
        if(login==null||!"0".equals(String.valueOf(login.opt("errno"))))
            throw new IOException("Account verification unavailable");
        JSONObject data=login.optJSONObject("data");
        String[] ids=new String[FIELDS.length];
        for(int i=0;i<FIELDS.length;i++){
            String a=number(login,FIELDS[i]);
            String b=number(data,FIELDS[i]);
            if(a!=null&&b!=null&&!a.equals(b))throw new IOException("Account verification is ambiguous");
            ids[i]=a!=null?a:b;
        }
        return new Observation(ids);
    }

    static String subject(JSONObject login)throws IOException{return observe(login).subject();}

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
