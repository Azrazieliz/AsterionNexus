package com.asterion.nexus;

import android.content.Context;
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.cos.COSName;
import com.tom_roush.pdfbox.pdmodel.*;
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle;
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo;
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.*;
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.*;
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.*;
import com.tom_roush.pdfbox.pdmodel.interactive.form.*;
import java.io.File;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Source-only authored Android regression. Run only after owner authorizes validation. */
public final class NexusPdfReferenceFixture {
    private static void require(boolean value,String message){if(!value)throw new AssertionError(message);}
    private static PDPageFitDestination numeric(int page){
        PDPageFitDestination d=new PDPageFitDestination();d.setPageNumber(page);return d;
    }
    private static PDAnnotationLink link(PDPage page,PDDestination dest){
        PDAnnotationLink a=new PDAnnotationLink();a.setRectangle(new PDRectangle(5,5,50,12));
        a.setPage(page);a.setDestination(dest);return a;
    }
    private static PDTextField field(PDAcroForm form,String name,PDPage page){
        PDTextField f=new PDTextField(form);f.setPartialName(name);
        PDAnnotationWidget w=f.getWidgets().get(0);
        w.setRectangle(new PDRectangle(10,30,60,15));w.setPage(page);
        return f;
    }
    private static void verifyProtectedReader(Context context)throws Exception{
        File input=File.createTempFile("nexus-protected-fixture-",".pdf",context.getCacheDir());
        try{
            try(PDDocument doc=new PDDocument()){
                doc.addPage(new PDPage(new PDRectangle(280,420)));
                com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission permission=
                    new com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission();
                permission.setCanModify(false);
                com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy policy=
                    new com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy("fixture-owner","fixture-reader",permission);
                policy.setEncryptionKeyLength(128);policy.setPreferAES(true);
                doc.protect(policy);doc.save(input);
            }
            byte[] original=java.nio.file.Files.readAllBytes(input.toPath());
            android.net.Uri uri=android.net.Uri.fromFile(input);
            boolean challenge=false;
            try(NexusPdfSession session=NexusPdfSession.open(context,uri)){
                throw new AssertionError("Protected PDF opened without its password");
            }catch(NexusPdfSession.PasswordRequired expected){challenge=true;}
            require(challenge,"Missing password challenge");
            boolean rejected=false;
            try(NexusPdfSession session=NexusPdfSession.open(context,uri,"incorrect-fixture-password")){
                throw new AssertionError("Wrong password was accepted");
            }catch(NexusPdfSession.PasswordRequired expected){rejected=true;}
            require(rejected,"Wrong password was not distinguished");
            try(NexusPdfSession session=NexusPdfSession.open(context,uri,"fixture-reader")){
                require(session.count==1,"Protected PDF page count mismatch");
                NexusPdfSession.Rendered page=session.render(0,600,false);
                try{require(page.bitmap.getWidth()>0&&page.bitmap.getHeight()>0,"Protected PDF rendering failed");}
                finally{page.bitmap.recycle();}
            }
            require(Arrays.equals(original,java.nio.file.Files.readAllBytes(input.toPath())),"Original encrypted bytes changed");
        }finally{input.delete();}
    }
    public static void verify(Context context)throws Exception{
        PDFBoxResourceLoader.init(context);
        verifyProtectedReader(context);
        File output=File.createTempFile("nexus-pdf-reference-",".pdf",context.getCacheDir());
        AtomicBoolean stop=new AtomicBoolean(false);
        try{
            List<String> expected;
            try(PDDocument doc=new PDDocument()){
                PDPage first=new PDPage(),omitted=new PDPage(),last=new PDPage();
                doc.addPage(first);doc.addPage(omitted);doc.addPage(last);
                PDDocumentCatalog catalog=doc.getDocumentCatalog();
                PDDocumentNameDictionary names=new PDDocumentNameDictionary(catalog);
                PDDestinationNameTreeNode tree=new PDDestinationNameTreeNode();
                Map<String,PDPageDestination> destinations=new TreeMap<>();
                destinations.put("retained",numeric(2));destinations.put("omitted",numeric(1));
                tree.setNames(destinations);names.setDests(tree);catalog.setNames(names);
                PDNamedDestination named=new PDNamedDestination();named.setNamedDestination("retained");
                PDAnnotationLink keep=link(first,named),drop=link(first,numeric(1));
                PDActionGoTo go=new PDActionGoTo();go.setDestination(numeric(0));catalog.setOpenAction(go);
                PDDocumentOutline outline=new PDDocumentOutline();catalog.setDocumentOutline(outline);
                PDOutlineItem a=new PDOutlineItem();a.setTitle("Retained");a.setDestination(numeric(2));outline.addLast(a);
                PDOutlineItem b=new PDOutlineItem();b.setTitle("Removed");b.setDestination(numeric(1));outline.addLast(b);
                PDAcroForm form=new PDAcroForm(doc);catalog.setAcroForm(form);
                PDTextField kept=field(form,"kept",first),removed=field(form,"removed",omitted);
                form.setFields(Arrays.asList(kept,removed));
                first.setAnnotations(Arrays.asList(keep,drop,kept.getWidgets().get(0)));
                omitted.setAnnotations(Collections.singletonList(removed.getWidgets().get(0)));
                NexusPdfReferences.reconcile(doc,Arrays.asList(first,omitted,last),new HashSet<>(Arrays.asList(0,2)),stop);
                doc.removePage(first);doc.removePage(omitted);doc.removePage(last);
                doc.addPage(last);doc.addPage(first);
                expected=NexusPdfReferences.evidence(doc,stop);
                require(first.getAnnotations().size()==2,"Deleted link or retained widget mismatch");
                require(form.getFields().size()==1&&form.getField("kept")!=null,"Omitted form field survived");
                require(outline.getFirstChild()!=null&&outline.getFirstChild().getNextSibling()==null,"Omitted bookmark survived");
                require(catalog.getNames().getDests().getNames().size()==1,"Omitted named destination survived");
                doc.save(output);
            }
            try(PDDocument reopened=PDDocument.load(output)){
                require(reopened.getNumberOfPages()==2,"Edited page count mismatch");
                require(expected.equals(NexusPdfReferences.evidence(reopened,stop)),"Reopened PDF reference graph differs");
                PDPage first=reopened.getPage(1),last=reopened.getPage(0);
                PDAnnotationLink link=(PDAnnotationLink)first.getAnnotations().get(0);
                PDNamedDestination named=(PDNamedDestination)link.getDestination();
                PDPageDestination destination=reopened.getDocumentCatalog().findNamedDestinationPage(named);
                require(destination.getPage().getCOSObject()==last.getCOSObject(),"Link did not retain original target after reorder");
            }
        }finally{output.delete();}
    }
}
