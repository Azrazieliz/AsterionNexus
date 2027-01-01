package com.openlocal.office.core;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import java.io.*;
import java.nio.charset.*;

/** Actual first reading-page text, not an invented book cover. The raster
 * contains only the visible subset of the native text projection. */
public final class FgTextPagePreview {
    public static final String KIND="native-text-page-v1";
    public static final int PAGE_CHARS=32768;
    private FgTextPagePreview(){}
    /** A checksum-bearing selected revision is independent of the lagging
     * folder index. Accept only its durable content key; legacy selections
     * still need a matching indexed checksum. A genuinely matching current
     * revision with contradictory bytes is not reusable. */
    public static String retainedChecksum(String exact,String indexed,boolean sameRevision){
        boolean exactValid=exact!=null&&exact.matches("[0-9a-f]{32}");
        boolean indexedValid=indexed!=null&&indexed.matches("[0-9a-f]{32}");
        if(exactValid)return sameRevision&&indexedValid&&!exact.equals(indexed)?null:exact;
        return exact==null&&sameRevision&&indexedValid?indexed:null;
    }

    public static boolean supported(String name){
        return name!=null&&name.toLowerCase(java.util.Locale.ROOT).matches(".*\\.(txt|md|docx|doc|rtf|html|htm|pptx|odt|ods|odp|sdocx|csv|xls|xlsx|fb2|mobi|azw|azw3)$");
    }
    public static String firstText(InputStream source)throws IOException{
        if(source==null)throw new IOException("Text source unavailable");
        CharsetDecoder decoder=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
        try(Reader reader=new BufferedReader(new InputStreamReader(source,decoder))){
            StringBuilder page=new StringBuilder();char[] block=new char[4096];
            while(page.length()<PAGE_CHARS+1){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Text preview stopped");
                int n=reader.read(block,0,Math.min(block.length,PAGE_CHARS+1-page.length()));
                if(n<0)break;if(n==0)throw new IOException("Incomplete text stream");
                page.append(block,0,n);
            }
            if(page.length()>PAGE_CHARS)page.setLength(Character.isHighSurrogate(page.charAt(PAGE_CHARS-1))?PAGE_CHARS-1:PAGE_CHARS);
            return page.toString();
        }
    }
    public static Bitmap render(String text){return render(text,-1L);}
    public static Bitmap render(String text,long earliestSourceText){
        if(text==null||text.isBlank())return null;
        final int width=720,height=960,margin=48,top=86;
        int end=Math.min(text.length(),PAGE_CHARS);
        if(end<text.length()&&Character.isHighSurrogate(text.charAt(end-1)))end--;
        CharSequence body=text.subSequence(0,end);
        TextPaint ink=new TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        ink.setColor(Color.rgb(36,42,49));ink.setTextSize(25);ink.setTypeface(Typeface.create("serif",Typeface.NORMAL));
        StaticLayout layout=StaticLayout.Builder.obtain(body,0,body.length(),ink,width-margin*2)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(true).setLineSpacing(3,1).build();
        int visibleEnd=layout.getLineEnd(layout.getLineForVertical(height-margin-top-1));
        if(earliestSourceText>=visibleEnd||body.subSequence(0,visibleEnd).toString().isBlank())return null;
        Bitmap image=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
        Canvas canvas=new Canvas(image);canvas.drawColor(Color.rgb(249,249,245));
        TextPaint label=new TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        label.setColor(Color.rgb(92,105,117));label.setTextSize(20);label.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        canvas.drawText("DOCUMENT · FIRST TEXT PAGE",margin,45,label);
        canvas.drawLine(margin,58,width-margin,58,label);
        canvas.save();canvas.clipRect(margin,top,width-margin,height-margin);
        canvas.translate(margin,top);layout.draw(canvas);canvas.restore();
        return image;
    }
}
