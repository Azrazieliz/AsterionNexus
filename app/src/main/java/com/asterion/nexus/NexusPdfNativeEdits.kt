package com.asterion.nexus

import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.cos.*
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.pdfwriter.ContentStreamWriter
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDColor
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Native PDF content-stream and annotation edits. Text replacement uses
 * the actual selected font and encoded text-showing operation; unrelated
 * graphics, images and resources remain native PDF objects. A compensating
 * TJ displacement preserves the text matrix of following content. */
internal object NexusPdfNativeEdits {
    data class TextChange(val page:Int,val ordinal:Int,val fingerprint:String,val replacement:String){
        fun json()=JSONObject().put("page",page).put("ordinal",ordinal).put("fingerprint",fingerprint).put("replacement",replacement)
        companion object{fun parse(j:JSONObject)=TextChange(j.getInt("page"),j.getInt("ordinal"),j.getString("fingerprint"),j.getString("replacement"))}
    }
    data class TextRun(val ordinal:Int,val fingerprint:String,val text:String,val font:String,val editable:Boolean)
    data class Rect(val left:Float,val bottom:Float,val right:Float,val top:Float){
        fun valid()=listOf(left,bottom,right,top).all{it.isFinite()&&it in 0f..1f}&&left<right&&bottom<top
        fun json()=JSONArray(listOf(left,bottom,right,top))
        companion object{fun parse(a:JSONArray)=Rect(a.getDouble(0).toFloat(),a.getDouble(1).toFloat(),a.getDouble(2).toFloat(),a.getDouble(3).toFloat())}
    }
    val markKinds=listOf("Note","Highlight","Underline","StrikeOut","Squiggly","Square","Circle")
    data class Mark(val id:String,val page:Int,val kind:String,val rect:Rect,val text:String){
        fun json()=JSONObject().put("id",id).put("page",page).put("kind",kind).put("rect",rect.json()).put("text",text)
        companion object{fun parse(j:JSONObject)=Mark(j.getString("id"),j.getInt("page"),j.getString("kind"),Rect.parse(j.getJSONArray("rect")),j.getString("text"))}
    }
    data class AnnotationChange(val page:Int,val ordinal:Int,val fingerprint:String,val remove:Boolean,val contents:String){
        fun json()=JSONObject().put("page",page).put("ordinal",ordinal).put("fingerprint",fingerprint).put("remove",remove).put("contents",contents)
        companion object{fun parse(j:JSONObject)=AnnotationChange(j.getInt("page"),j.getInt("ordinal"),j.getString("fingerprint"),j.getBoolean("remove"),j.getString("contents"))}
    }
    data class Annotation(val ordinal:Int,val fingerprint:String,val type:String,val contents:String,
                          val canEdit:Boolean,val canRemove:Boolean)
    private data class State(val font:PDFont?=null,val fontKey:String="",val size:Double=0.0,
                             val character:Double=0.0,val word:Double=0.0)
    private data class Decoded(val text:String,val advance:Double)
    private data class Scan(val tokens:List<Any>,val runs:List<TextRun>)
    private fun active(stop:AtomicBoolean){
        if(stop.get()||Thread.currentThread().isInterrupted)throw InterruptedIOException("PDF edit interrupted")
    }
    private fun hash(bytes:ByteArray)=NexusCorpusProtocol.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun number(value:Any?)=(value as? COSNumber)?.floatValue()?.toDouble()?.takeIf{it.isFinite()}
        ?:error("Invalid PDF text state operand")
    private fun decoded(string:COSString,state:State):Decoded{
        val font=checkNotNull(state.font)
        check(state.size.isFinite()&&state.size!=0.0){"Zero-sized text cannot retain a changed text advance"}
        val out=StringBuilder();var advance=0.0
        val input=ByteArrayInputStream(string.bytes)
        while(input.available()>0){
            val before=input.available();val code=font.readCode(input);val length=before-input.available()
            check(length>0){"PDF font made no decoding progress"}
            out.append(font.toUnicode(code)?:error("Selected font has no Unicode mapping for a glyph"))
            val vector=font.getDisplacement(code)
            val displacement=if(font.isVertical)vector.y.toDouble() else vector.x.toDouble()
            advance+=displacement*1000.0+(state.character+if(length==1&&code==32)state.word else 0.0)*1000.0/state.size
        }
        check(advance.isFinite()){"Invalid PDF text advance"}
        return Decoded(out.toString(),advance)
    }
    private fun decodeOperand(operand:Any,state:State):Decoded{
        if(operand is COSString)return decoded(operand,state)
        val a=operand as? COSArray?:error("Unsupported PDF text operand")
        val out=StringBuilder();var advance=0.0
        for(i in 0 until a.size()){
            when(val item=a.getObject(i)){
                is COSString->{val d=decoded(item,state);out.append(d.text);advance+=d.advance}
                is COSNumber->advance-=number(item)
                else->error("Unsupported PDF text array operand")
            }
        }
        check(advance.isFinite());return Decoded(out.toString(),advance)
    }
    internal fun compensation(oldAdvance:Double,newAdvance:Double):Float{
        val result=(newAdvance-oldAdvance).toFloat()
        require(result.isFinite())
        return result
    }
    private fun fingerprint(ordinal:Int,state:State,operands:List<Any>,operator:Operator):String{
        val buffer=ByteArrayOutputStream()
        buffer.write((ordinal.toString()+"\n"+state.fontKey+"\n"+state.size+"\n"+state.character+"\n"+state.word+"\n").toByteArray(Charsets.UTF_8))
        ContentStreamWriter(buffer).writeTokens(operands+operator)
        return hash(buffer.toByteArray())
    }
    private fun scan(page:PDPage,changes:List<TextChange>,stop:AtomicBoolean):Scan{
        active(stop)
        require(changes.map{it.ordinal}.distinct().size==changes.size)
        val requested=changes.associateBy{it.ordinal};val used=HashSet<Int>()
        val parser=PDFStreamParser(page);parser.parse();active(stop)
        val output=ArrayList<Any>();val operands=ArrayList<Any>();val stack=ArrayDeque<State>()
        val runs=ArrayList<TextRun>();var state=State();var inText=false;var ordinal=0
        for(token in parser.tokens){
            active(stop)
            if(token !is Operator){operands.add(token);continue}
            when(token.name){
                "q"->stack.addLast(state)
                "Q"->{state=if(stack.isEmpty())State() else stack.removeLast()}
                "BT"->inText=true
                "ET"->inText=false
                "Tf"->state=try{
                    val name=operands[0] as COSName
                    State(page.resources?.getFont(name),name.name,number(operands[1]),state.character,state.word)
                }catch(e:Exception){state.copy(font=null,fontKey="",size=0.0)}
                "Tc"->state=state.copy(character=number(operands.single()))
                "Tw"->state=state.copy(word=number(operands.single()))
                "gs"->{
                    val name=operands.singleOrNull() as? COSName
                    if(name!=null){
                        try{
                            val setting=page.resources?.getExtGState(name)?.fontSetting
                            if(setting!=null)state=state.copy(font=setting.font,fontKey="gs:"+name.name,size=setting.fontSize.toDouble())
                        }catch(e:Exception){state=state.copy(font=null,fontKey="",size=0.0)}
                    }
                }
            }
            if(token.name in setOf("Tj","TJ","'","\"")){
                val index=ordinal++
                if(token.name=="\""&&operands.size==3){
                    state=state.copy(word=number(operands[0]),character=number(operands[1]))
                }
                val fp=fingerprint(index,state,operands,token)
                val before=if(inText&&state.font!=null)runCatching{
                    val expected=if(token.name=="\"")3 else 1
                    check(operands.size==expected)
                    decodeOperand(operands.last(),state)
                }.getOrNull()else null
                val editable=before!=null
                runs.add(TextRun(index,fp,before?.text.orEmpty(),state.font?.name.orEmpty(),editable))
                val change=requested[index]
                if(change!=null){
                    check(change.fingerprint==fp&&before!=null&&editable){"Selected native PDF text run changed or is not representable"}
                    val font=checkNotNull(state.font)
                    val encoded=try{font.encode(change.replacement)}
                        catch(e:Exception){throw IllegalArgumentException("The selected PDF font cannot encode the requested text",e)}
                    val replacement=COSString(encoded)
                    val next=decoded(replacement,state)
                    check(next.text==change.replacement){"Requested glyphs do not have an exact Unicode round trip in the selected font"}
                    val tj=COSArray();tj.add(replacement)
                    val offset=compensation(checkNotNull(before).advance,next.advance)
                    if(offset!=0f)tj.add(COSFloat(offset))
                    if(token.name=="\""){
                        output.add(operands[0]);output.add(Operator.getOperator("Tw"))
                        output.add(operands[1]);output.add(Operator.getOperator("Tc"))
                    }
                    if(token.name=="'"||token.name=="\"")output.add(Operator.getOperator("T*"))
                    output.add(tj);output.add(Operator.getOperator("TJ"));used.add(index)
                    operands.clear();continue
                }
            }
            output.addAll(operands);output.add(token);operands.clear()
        }
        check(operands.isEmpty()&&used==requested.keys){"Selected native text operation unavailable"}
        return Scan(output,runs)
    }
    fun textRuns(page:PDPage,stop:AtomicBoolean):List<TextRun> = scan(page,emptyList(),stop).runs
    fun applyText(doc:PDDocument,page:PDPage,changes:List<TextChange>,stop:AtomicBoolean){
        if(changes.isEmpty())return
        val scanned=scan(page,changes,stop)
        val replacement=PDStream(doc)
        replacement.createOutputStream(COSName.FLATE_DECODE).use{out->
            // Emit the same native operator stream with only the bound text
            // operations changed. Inline images are retained by the writer.
            ContentStreamWriter(out).writeTokens(scanned.tokens)
        }
        active(stop);page.setContents(replacement)
    }

    /** Normalize a visible page coordinate back to its unrotated crop box.
     * PdfRenderer/PDFBox display coordinates have their origin at top left. */
    internal fun unrotate(x:Float,y:Float,rotation:Int):Pair<Float,Float>{
        require(x.isFinite()&&y.isFinite()&&x in 0f..1f&&y in 0f..1f)
        return when(Math.floorMod(rotation,360)){
            0->x to (1f-y)
            90->y to x
            180->(1f-x) to y
            270->(1f-y) to (1f-x)
            else->error("Invalid PDF page rotation")
        }
    }
    internal fun rectangle(first:Pair<Float,Float>,last:Pair<Float,Float>,note:Boolean):Rect{
        return if(note){
            val x=first.first;val y=first.second
            Rect(min(x,0.96f),min(y,0.96f),max(min(x,0.96f)+0.04f,x),max(min(y,0.96f)+0.04f,y))
        }else Rect(min(first.first,last.first),min(first.second,last.second),max(first.first,last.first),max(first.second,last.second))
    }
    private fun annotationFingerprint(a:PDAnnotation):String{
        val r=a.rectangle
        val row=JSONArray().put(a.subtype.orEmpty()).put(a.annotationName.orEmpty()).put(a.contents.orEmpty())
            .put(a.annotationFlags).put(if(r==null)JSONObject.NULL else JSONArray(listOf(r.lowerLeftX,r.lowerLeftY,r.upperRightX,r.upperRightY)))
        if(a is PDAnnotationTextMarkup)row.put(JSONArray(a.quadPoints.toList()))
        return hash(row.toString().toByteArray(Charsets.UTF_8))
    }
    fun annotationEvidence(page:PDPage):List<String> = page.annotations.map(::annotationFingerprint)
    fun annotations(page:PDPage):List<Annotation> = page.annotations.mapIndexed{index,a->
        val locked=a.isReadOnly||a.isLocked
        val normal=a !is PDAnnotationWidget&&a !is PDAnnotationLink&&a !is PDAnnotationPopup
        Annotation(index,annotationFingerprint(a),a.subtype.orEmpty(),a.contents.orEmpty(),
            normal&&!locked&&!a.isLockedContents&&(a is PDAnnotationText||a is PDAnnotationTextMarkup),
            normal&&!locked)
    }
    private fun validMark(mark:Mark){
        require(UUID.fromString(mark.id).toString()==mark.id&&mark.kind in markKinds&&mark.rect.valid())
    }
    fun validate(count:Int,text:List<TextChange>,marks:List<Mark>,annotations:List<AnnotationChange>){
        require(text.all{it.page in 0 until count&&it.ordinal>=0&&it.fingerprint.matches(Regex("[0-9a-f]{64}"))})
        require(text.map{it.page to it.ordinal}.distinct().size==text.size)
        require(marks.all{it.page in 0 until count});marks.forEach(::validMark)
        require(marks.map{it.id}.distinct().size==marks.size)
        require(annotations.all{it.page in 0 until count&&it.ordinal>=0&&it.fingerprint.matches(Regex("[0-9a-f]{64}"))})
        require(annotations.map{it.page to it.ordinal}.distinct().size==annotations.size)
    }
    fun applyAnnotations(doc:PDDocument,page:PDPage,changes:List<AnnotationChange>,marks:List<Mark>,stop:AtomicBoolean){
        if(changes.isEmpty()&&marks.isEmpty())return
        val original=page.annotations.toList();val evidence=annotations(page)
        val removed=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<COSDictionary,Boolean>())
        for(change in changes){
            active(stop)
            val old=original.getOrNull(change.ordinal)?:error("Selected PDF annotation unavailable")
            val known=evidence[change.ordinal]
            check(known.fingerprint==change.fingerprint){"Selected PDF annotation changed"}
            if(change.remove){
                check(known.canRemove){"Selected annotation cannot be removed"}
                removed.add(old.cosObject)
                if(old is PDAnnotationMarkup)old.popup?.let{removed.add(it.cosObject)}
            }else{
                check(known.canEdit){"Selected annotation contents cannot be edited"}
                old.contents=change.contents
            }
        }
        val kept=original.filter{it.cosObject !in removed}.toMutableList()
        for(a in kept)if(a is PDAnnotationMarkup){
            val reply=a.inReplyTo
            if(reply!=null&&reply.cosObject in removed)a.cosObject.removeItem(COSName.getPDFName("IRT"))
        }
        val crop=page.cropBox
        for(mark in marks){
            active(stop);validMark(mark)
            val r=mark.rect
            val l=crop.lowerLeftX+r.left*crop.width;val b=crop.lowerLeftY+r.bottom*crop.height
            val right=crop.lowerLeftX+r.right*crop.width;val t=crop.lowerLeftY+r.top*crop.height
            val annotation:PDAnnotation=when(mark.kind){
                "Note"->PDAnnotationText().apply{name=PDAnnotationText.NAME_NOTE}
                "Square","Circle"->PDAnnotationSquareCircle(mark.kind)
                else->PDAnnotationTextMarkup(mark.kind).apply{quadPoints=floatArrayOf(l,t,right,t,l,b,right,b)}
            }
            annotation.rectangle=PDRectangle(l,b,right-l,t-b)
            annotation.annotationName=mark.id
            annotation.contents=mark.text
            annotation.color=PDColor(if(mark.kind=="Highlight"||mark.kind=="Note")floatArrayOf(1f,0.82f,0.12f)else floatArrayOf(0.78f,0.18f,0.18f),PDDeviceRGB.INSTANCE)
            annotation.isPrinted=true
            annotation.page=page
            if(annotation is PDAnnotationMarkup&&mark.kind=="Highlight")annotation.constantOpacity=0.35f
            annotation.constructAppearances(doc)
            kept.add(annotation)
        }
        active(stop);page.annotations=kept
    }
}
