package com.asterion.nexus;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.Build;
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.io.MemoryUsageSetting;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.pdmodel.PDPage;
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException;
import com.tom_roush.pdfbox.rendering.PDFRenderer;
import com.tom_roush.pdfbox.rendering.ImageType;
import android.os.ParcelFileDescriptor;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

/** One pinned, read-only native PDF descriptor for an actual reader session.
 * The reader never renders to JPEG/Base64 and decodes that representation
 * again. The provider remains responsible for its exact read-only original.
 */
final class NexusPdfSession implements AutoCloseable {
    static final class Rendered {
        final Bitmap bitmap;
        final int sourceWidth,sourceHeight;
        Rendered(Bitmap bitmap,int width,int height){
            this.bitmap=bitmap;sourceWidth=width;sourceHeight=height;
        }
    }
    private final ReentrantLock access=new ReentrantLock(true);
    private final AtomicBoolean closed=new AtomicBoolean();
    static final class PasswordRequired extends IOException {
        PasswordRequired(Throwable cause){super("PDF password required or security handler unsupported",cause);}
    }
    private PdfRenderer renderer;
    private PDDocument protectedDocument;
    private PDFRenderer protectedRenderer;
    final int count;
    static boolean supportsPages(int count){return count>0&&count<=100000;}
    private NexusPdfSession(PdfRenderer renderer)throws IOException{
        this.renderer=renderer;count=renderer.getPageCount();
        if(!supportsPages(count))throw new IOException("PDF page count is outside the reader's supported range");
    }
    private NexusPdfSession(PDDocument document)throws IOException{
        protectedDocument=document;protectedRenderer=new PDFRenderer(document);count=document.getNumberOfPages();
        if(!supportsPages(count))throw new IOException("PDF page count is outside the reader's supported range");
    }
    static NexusPdfSession open(Context context,Uri uri)throws IOException{
        return open(context,uri,null);
    }
    static NexusPdfSession open(Context context,Uri uri,String password)throws IOException{
        // Authorization failures opening the selected URI are not password
        // failures. Only the PDF parser's security exception triggers a prompt.
        ParcelFileDescriptor fd=context.getContentResolver().openFileDescriptor(uri,"r");
        if(fd==null)throw new IOException("Cannot open a seekable PDF original");
        if(password!=null&&Build.VERSION.SDK_INT<35){
            // Older Android cannot pass a password to PdfRenderer. The existing
            // PDFBox dependency reads the same descriptor using private parser
            // scratch storage, without publishing a decrypted document.
            PDDocument document=null;
            try(ParcelFileDescriptor.AutoCloseInputStream input=new ParcelFileDescriptor.AutoCloseInputStream(fd)){
                PDFBoxResourceLoader.init(context.getApplicationContext());
                MemoryUsageSetting memory=MemoryUsageSetting.setupMixed(32L*1024L*1024L).setTempDir(context.getCacheDir());
                document=PDDocument.load(input,password,memory);
                return new NexusPdfSession(document);
            }catch(IOException|RuntimeException|Error failure){
                if(document!=null)try{document.close();}catch(IOException cleanup){failure.addSuppressed(cleanup);}
                if(failure instanceof InvalidPasswordException)throw new PasswordRequired(failure);
                throw failure;
            }
        }
        PdfRenderer renderer=null;
        try{
            try{
                renderer=password!=null?Api35.open(fd,password):new PdfRenderer(fd);
            }catch(SecurityException protectedPdf){
                throw new PasswordRequired(protectedPdf);
            }
            return new NexusPdfSession(renderer);
        }catch(IOException|RuntimeException|Error failure){
            try{
                if(renderer!=null)renderer.close();
                else fd.close();
            }catch(Exception cleanup){failure.addSuppressed(cleanup);}
            throw failure;
        }
    }
    @android.annotation.TargetApi(35)
    private static final class Api35{
        static PdfRenderer open(ParcelFileDescriptor fd,String password)throws IOException{
            return new PdfRenderer(fd,new android.graphics.pdf.LoadParams.Builder().setPassword(password).build());
        }
    }
    private void checkOpen()throws IOException{
        if(closed.get()||(renderer==null&&protectedRenderer==null))throw new IOException("PDF reader closed");
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("PDF page cancelled");
    }
    Rendered render(int index,int viewport,boolean horizontal)throws IOException{
        try{access.lockInterruptibly();}
        catch(InterruptedException interrupted){
            Thread.currentThread().interrupt();throw new InterruptedIOException("PDF page cancelled");
        }
        try{
            checkOpen();
            if(index<0||index>=count)throw new IOException("PDF page out of bounds");
            if(protectedRenderer!=null){
                PDPage page=protectedDocument.getPage(index);
                float width=page.getCropBox().getWidth(),height=page.getCropBox().getHeight();
                int rotation=Math.floorMod(page.getRotation(),360);
                if(rotation==90||rotation==270){float swap=width;width=height;height=swap;}
                if(!Float.isFinite(width)||!Float.isFinite(height)||width<=0||height<=0)
                    throw new IOException("Invalid PDF page geometry");
                int w=Math.max(1,(int)Math.ceil(width)),h=Math.max(1,(int)Math.ceil(height));
                int[] dimensions=NexusReaderPagePolicy.pdfRasterSize(w,h,viewport,horizontal);
                float scale=Math.min(dimensions[0]/width,dimensions[1]/height);
                checkOpen();
                Bitmap image=protectedRenderer.renderImage(index,scale,ImageType.RGB);
                boolean returned=false;
                try{
                    checkOpen();returned=true;
                    return new Rendered(image,w,h);
                }finally{if(!returned)image.recycle();}
            }
            try(PdfRenderer.Page page=renderer.openPage(index)){
                int w=page.getWidth(),h=page.getHeight();
                int[] dimensions=NexusReaderPagePolicy.pdfRasterSize(w,h,viewport,horizontal);
                Bitmap image=Bitmap.createBitmap(dimensions[0],dimensions[1],Bitmap.Config.ARGB_8888);
                boolean returned=false;
                try{
                    checkOpen();
                    image.eraseColor(Color.WHITE);
                    page.render(image,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                    checkOpen();
                    returned=true;
                    return new Rendered(image,w,h);
                }finally{if(!returned)image.recycle();}
            }
        }finally{
            access.unlock();
            // The close request can arrive just before unlock. Retest after
            // releasing access so neither side misses the final close.
            if(closed.get())close();
        }
    }
    private void closeRenderer(){
        PdfRenderer old=renderer;renderer=null;
        if(old!=null)old.close();
        PDDocument document=protectedDocument;
        protectedDocument=null;protectedRenderer=null;
        if(document!=null)try{document.close();}catch(IOException ignored){}
    }
    @Override public void close(){
        closed.set(true);
        // Do not block the UI while a remote descriptor is rendering a page.
        // Its owner releases the renderer when that in-flight operation exits.
        if(access.tryLock())try{closeRenderer();}finally{access.unlock();}
    }
}
