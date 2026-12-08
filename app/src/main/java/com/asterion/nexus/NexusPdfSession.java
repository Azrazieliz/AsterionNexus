package com.asterion.nexus;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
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
    private PdfRenderer renderer;
    final int count;
    private NexusPdfSession(PdfRenderer renderer)throws IOException{
        this.renderer=renderer;count=renderer.getPageCount();
        if(count<=0||count>100000)throw new IOException("PDF page count is outside the reader's supported range");
    }
    static NexusPdfSession open(Context context,Uri uri)throws IOException{
        ParcelFileDescriptor fd=context.getContentResolver().openFileDescriptor(uri,"r");
        if(fd==null)throw new IOException("Cannot open a seekable PDF original");
        PdfRenderer renderer=null;
        try{
            renderer=new PdfRenderer(fd); // takes ownership on success
            return new NexusPdfSession(renderer);
        }catch(IOException|RuntimeException|Error failure){
            try{
                if(renderer!=null)renderer.close();
                else fd.close();
            }catch(Exception cleanup){failure.addSuppressed(cleanup);}
            throw failure;
        }
    }
    private void checkOpen()throws IOException{
        if(closed.get()||renderer==null)throw new IOException("PDF reader closed");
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
    }
    @Override public void close(){
        closed.set(true);
        // Do not block the UI while a remote descriptor is rendering a page.
        // Its owner releases the renderer when that in-flight operation exits.
        if(access.tryLock())try{closeRenderer();}finally{access.unlock();}
    }
}
