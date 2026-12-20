package com.asterion.nexus;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Page and viewport state belongs to one exact retained Writing output. */
public record NexusGeneratedWritingBinding(String locator,String producer,String revision,String sha,long bytes) {
    String identity(){
        return "generated-writing:"+locator+":"+producer+":"+revision+":"+sha+":"+bytes;
    }

    void verifyBody(byte[] content)throws IOException{
        if(content.length!=bytes)throw changed();
        byte[] expected=new byte[32];
        if(sha.length()!=expected.length*2)throw changed();
        for(int i=0;i<expected.length;i++){
            int hi=Character.digit(sha.charAt(i*2),16),lo=Character.digit(sha.charAt(i*2+1),16);
            if(hi<0||lo<0)throw changed();
            expected[i]=(byte)(hi*16+lo);
        }
        try{
            if(!MessageDigest.isEqual(expected,MessageDigest.getInstance("SHA-256").digest(content)))throw changed();
        }catch(NoSuchAlgorithmException unavailable){throw new IOException("Cannot verify retained Writing",unavailable);}
    }

    private static IOException changed(){return new IOException("The retained Writing bytes changed");}
}
