package com.openlocal.office.core;

import java.net.URLDecoder;
import java.io.UnsupportedEncodingException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Parse only a bounded authenticated TeraBox web bootstrap response.
 * This performs no network request and cannot authorize a destination. */
public final class FgProviderWriteToken {
    private static final String[] MARKERS={
        "function%20fn%28a%29%7Bwindow.jsToken%20%3D%20a%7D%3Bfn%28%22",
        "fn%28%22"
    };
    private static final Pattern PLAIN=Pattern.compile(
        "(?:window\\.)?\\bjsToken['\"]?\\s*[=:]\\s*['\"]([^'\"\\r\\n]{8,1024})['\"]");
    private FgProviderWriteToken(){}

    public static String extract(String html,int minimum){
        if(html==null||html.length()>5*1024*1024||minimum<8||minimum>12)return "";
        for(String marker:MARKERS){
            int begin=html.indexOf(marker);
            if(begin<0)continue;
            int from=begin+marker.length(),to=html.indexOf("%22%29",from);
            if(to>from&&to-from<2048){
                // This span is an opaque script value, not form data.
                try{
                    String token=URLDecoder.decode(html.substring(from,to).replace("+","%2B"),"UTF-8");
                    if(valid(token,minimum))return token;
                }catch(IllegalArgumentException malformed){/* Try the plain authenticated bootstrap. */}
                catch(UnsupportedEncodingException impossible){throw new IllegalStateException("UTF-8 unavailable",impossible);}
            }
        }
        Matcher m=PLAIN.matcher(html);
        while(m.find())if(valid(m.group(1),minimum))return m.group(1);
        return "";
    }

    static boolean valid(String token,int minimum){
        return token!=null&&token.length()>=minimum&&token.length()<=1024&&
            token.chars().allMatch(c->c>=33&&c<=126&&c!=';'&&c!=','&&c!='"'&&c!='\\');
    }
}
