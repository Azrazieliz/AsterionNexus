package com.azrael.pixivdumpsync

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import com.asterion.nexus.NexusComicOutputProof
import com.asterion.nexus.NexusComicResources
import com.asterion.nexus.NexusPhoneBudget
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.cos.*
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.security.MessageDigest
import kotlin.math.abs

/**
 * Exact whole-page image admission, not a generic PDF resource exporter.
 * Only one ordinary image paint under the entire visible page geometry is
 * eligible. Native PDFBox decoding is compared at the image's own pixel
 * dimensions against the independent Android page renderer. Any mismatch,
 * crop, additional content, mask, orientation, or unsupported resource
 * semantics retains the normal complete-page renderer instead.
 */
internal object NexusPdfNativeRaster {
    const val POLICY="exact-whole-page-embedded-raster-v1"
    data class Source(val bitmap:Bitmap,val evidence:JSONObject)

    fun open(c:Context,pinned:File,stage:File,check:()->Unit):PDDocument? {
        check()
        val available=NexusPhoneBudget.spendable(stage)
        if(available<=32L*1024*1024)return null
        return try{
            PDFBoxResourceLoader.init(c.applicationContext)
            PDDocument.load(pinned,MemoryUsageSetting.setupMixed(24L*1024*1024,available).setTempDir(stage)).let{doc->
                try{
                    check()
                    if(doc.isEncrypted||!doc.currentAccessPermission.canExtractContent()){
                        doc.close();null
                    }else doc
                }catch(e:Throwable){doc.close();throw e}
            }
        }catch(e:InterruptedIOException){throw e}
        catch(_:IOException){check();null}
        catch(_:RuntimeException){check();null}
    }

    private fun digest(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt() and 255)}
    private fun named(name:String)=COSName.getPDFName(name)
    private fun content(page:PDPage,check:()->Unit):ByteArray? {
        // A whole-page image paint needs only a handful of operators. This
        // is an eligibility bound for this optional extraction route, not a
        // limit on input PDF size or complete vector-page rendering.
        val out=ByteArrayOutputStream()
        page.contents.use{input->
            val bytes=ByteArray(4096)
            while(true){
                check();val n=input.read(bytes)
                if(n<0)break
                if(n==0||out.size()+n>64*1024)return null
                out.write(bytes,0,n)
            }
        }
        return out.toByteArray()
    }

    private fun extract(c:Context,source:PDPage,actual:PdfRenderer.Page,check:()->Unit):Source? {
        check()
        val dict=source.cosObject
        val annotations=dict.getDictionaryObject(named("Annots"))
        if(annotations!=null&&(annotations !is COSArray||annotations.size()!=0))return null
        if(listOf("Group","OC","AA").any{dict.getDictionaryObject(named(it))!=null}||
            source.rotation!=0)return null
        val unit=dict.getDictionaryObject(named("UserUnit"))
        if(unit!=null&&(unit !is COSNumber||unit.floatValue()!=1f))return null
        val media=source.mediaBox;val crop=source.cropBox
        fun rectangle(r:com.tom_roush.pdfbox.pdmodel.common.PDRectangle)=
            listOf(r.lowerLeftX,r.lowerLeftY,r.upperRightX,r.upperRightY)
        if(rectangle(media)!=rectangle(crop)||rectangle(crop).any{!it.isFinite()}||
            crop.width<=0f||crop.height<=0f)return null
        if(abs(crop.width-actual.width)>0.001f||abs(crop.height-actual.height)>0.001f)return null
        val contents=content(source,check)?:return null
        val parser=PDFStreamParser(contents)
        parser.parse()
        val all=parser.tokens
        fun operator(token:Any?,name:String)=token is Operator&&token.name==name
        // Exactly six matrix numbers, cm, image name, Do; q/Q are
        // optional. No text, clipping, path, blend or nested-form paint.
        val run=if(all.size==11&&operator(all.first(),"q")&&operator(all.last(),"Q"))
            all.subList(1,all.lastIndex) else all
        if(run.size!=9||!operator(run[6],"cm")||run[7] !is COSName||!operator(run[8],"Do"))return null
        val m=run.take(6).map{(it as? COSNumber)?.floatValue()?.takeIf(Float::isFinite)?:return null}
        if(m[1]!=0f||m[2]!=0f||m[0]<=0f||m[3]<=0f||
            abs(m[0]-crop.width)>0.0001f||abs(m[3]-crop.height)>0.0001f||
            abs(m[4]-crop.lowerLeftX)>0.0001f||abs(m[5]-crop.lowerLeftY)>0.0001f)return null
        val resources=source.resources?:return null
        val name=run[7] as COSName
        val image=resources.getXObject(name) as? PDImageXObject?:return null
        val stream=image.cosObject
        if(listOf("SMask","Mask","ImageMask","Decode","OC","Alternates","OPI","SMaskInData")
                .any{stream.getDictionaryObject(named(it))!=null}||
            stream.getBoolean(named("Interpolate"),false))return null
        val space=stream.getDictionaryObject(named("ColorSpace"))
        if(space!=named("DeviceRGB")&&space!=named("DeviceGray"))return null
        val bits=image.bitsPerComponent
        if(bits!=8&&!(bits==1&&space==named("DeviceGray")))return null
        val width=image.width;val height=image.height
        if(width<=0||height<=0)return null
        // Do not change the page's physical display aspect by exporting a
        // stretched embedded image. Require proportional placement within
        // the precision of its original pixel lattice.
        if(abs(width.toDouble()*crop.height/crop.width-height)>0.25)return null
        NexusComicResources.page(c,width,height)
        check()
        // Fresh image wrapper prevents recycling a PDFBox resource-cache
        // bitmap that another page can reference.
        val decoded=PDImageXObject(PDStream(stream),resources).image?:return null
        var retained=false
        try{
            if(decoded.width!=width||decoded.height!=height)return null
            val expected=NexusComicOutputProof.planned(decoded){check();false}
            val rendered=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
            val actualHash=try{
                rendered.eraseColor(Color.WHITE)
                val matrix=Matrix().apply{setScale(width.toFloat()/actual.width,height.toFloat()/actual.height)}
                actual.render(rendered,null,matrix,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                check()
                NexusComicOutputProof.planned(rendered){check();false}
            }finally{rendered.recycle()}
            if(actualHash!=expected)return null
            val proof=JSONObject().put("policy",POLICY).put("resourceName",name.name)
                .put("contentSha256",digest(contents)).put("imageWidth",width).put("imageHeight",height)
                .put("bitsPerComponent",bits).put("singleFullPagePaint",true)
                .put("independentNativePagePixelSha256",actualHash).put("decodedImagePixelSha256",expected)
                .put("allPagePixelsMatched",true)
            retained=true
            return Source(decoded,proof)
        }finally{if(!retained)decoded.recycle()}
    }

    fun page(c:Context,document:PDDocument?,index:Int,actual:PdfRenderer.Page,check:()->Unit):Source? {
        if(document==null||index !in 0 until document.numberOfPages)return null
        return try{extract(c,document.getPage(index),actual,check)}
        catch(e:InterruptedIOException){throw e}
        catch(e:NexusPhoneBudget.NotReady){throw e}
        catch(_:IOException){check();null}
        catch(_:RuntimeException){check();null}
    }
}
