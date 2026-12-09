package com.asterion.nexus;

import com.tom_roush.pdfbox.cos.*;
import com.tom_roush.pdfbox.pdmodel.*;
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.*;
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.*;
import com.tom_roush.pdfbox.pdmodel.interactive.form.*;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Keep local PDF navigation attached to source page identities, not mutable indexes.
 * No document actions are executed. Removed targets are removed, never redirected. */
final class NexusPdfReferences {
    private static COSName key(String s) { return COSName.getPDFName(s); }
    private static COSBase get(COSDictionary d,String k) { return d.getDictionaryObject(key(k)); }
    private static COSDictionary dict(COSBase b) { return b instanceof COSDictionary?(COSDictionary)b:null; }
    private static void set(COSDictionary d,String k,COSBase b) {
        if(b==null)d.removeItem(key(k)); else d.setItem(key(k),b);
    }
    private static void check(AtomicBoolean stop) throws IOException {
        if(stop.get()||Thread.currentThread().isInterrupted())throw new IOException("Cancelled PDF reference reconciliation");
    }
    private static <T> Set<T> identities(){return Collections.newSetFromMap(new IdentityHashMap<T,Boolean>());}
    private static String name(COSBase b){
        if(b instanceof COSName)return ((COSName)b).getName();
        if(b instanceof COSString)return ((COSString)b).getString();
        return null;
    }
    private final List<PDPage> pages;
    private final Set<Integer> retained;
    private final AtomicBoolean stop;
    private final IdentityHashMap<COSDictionary,Integer> indexes=new IdentityHashMap<>();
    private final Map<String,COSBase> named=new TreeMap<>();
    private final Map<String,COSBase> treeNames=new TreeMap<>();
    private final Map<String,COSBase> legacyNames=new TreeMap<>();
    private final IdentityHashMap<COSDictionary,List<COSDictionary>> actionMemo=new IdentityHashMap<>();
    private final Set<COSDictionary> activeActions=identities();
    private final Set<COSDictionary> activeOutlines=identities();
    private final Set<COSDictionary> activeFields=identities();
    private final IdentityHashMap<COSDictionary,Integer> widgetPages=new IdentityHashMap<>();
    private final Set<COSDictionary> removedFields=identities();
    private final List<String> audit=new ArrayList<>();
    private final COSDictionary catalog;

    private NexusPdfReferences(PDDocument doc,List<PDPage> pages,Set<Integer> retained,AtomicBoolean stop) throws IOException{
        this.pages=pages;this.retained=retained;this.stop=stop;
        catalog=doc.getDocumentCatalog().getCOSObject();
        for(int i=0;i<pages.size();i++){
            check(stop);indexes.put(pages.get(i).getCOSObject(),i);
            for(PDAnnotation a:pages.get(i).getAnnotations()){
                if(a instanceof PDAnnotationWidget){
                    Integer old=widgetPages.put(a.getCOSObject(),i);
                    if(old!=null&&old!=i)throw new IOException("Widget belongs to multiple source pages");
                }
            }
        }
        COSDictionary legacy=dict(get(catalog,"Dests"));
        if(legacy!=null)for(COSName k:legacy.keySet())legacyNames.put(k.getName(),legacy.getDictionaryObject(k));
        COSDictionary names=dict(get(catalog,"Names"));
        COSDictionary tree=names==null?null:dict(get(names,"Dests"));
        if(tree!=null)readTree(tree,identities(),0);
        named.putAll(legacyNames);
        named.putAll(treeNames);
    }
    private void readTree(COSDictionary d,Set<COSDictionary> seen,int depth) throws IOException{
        check(stop);if(depth>128||!seen.add(d))throw new IOException("Invalid PDF destination name tree");
        COSBase n=get(d,"Names");
        if(n instanceof COSArray){
            COSArray a=(COSArray)n;
            if((a.size()&1)!=0)throw new IOException("Invalid named destination pairs");
            for(int i=0;i<a.size();i+=2){
                String k=name(a.getObject(i));COSBase v=a.getObject(i+1);
                if(k==null||v==null||treeNames.put(k,v)!=null)throw new IOException("Ambiguous PDF destination name");
            }
        }
        COSBase k=get(d,"Kids");
        if(k instanceof COSArray){
            COSArray a=(COSArray)k;
            for(int i=0;i<a.size();i++){
                COSDictionary kid=dict(a.getObject(i));
                if(kid==null)throw new IOException("Invalid PDF name tree child");
                readTree(kid,seen,depth+1);
            }
        }
    }
    private COSArray resolve(COSBase destination,Set<String> seen) throws IOException {
        check(stop);
        if(destination instanceof COSArray)return (COSArray)destination;
        COSDictionary d=dict(destination);
        if(d!=null){COSBase b=get(d,"D");return b instanceof COSArray?(COSArray)b:null;}
        String n=name(destination);
        if(n==null||seen.size()>128||!seen.add(n))return null;
        return resolve(named.get(n),seen);
    }
    private int index(COSArray a){
        if(a==null||a.size()<2||!(a.getObject(1) instanceof COSName))return -1;
        COSBase page=a.getObject(0);
        if(page instanceof COSInteger){
            long n=((COSInteger)page).longValue();
            return n>=0&&n<pages.size()?(int)n:-1;
        }
        Integer n=indexes.get(dict(page));return n==null?-1:n;
    }
    private boolean keepDestination(COSBase dest) throws IOException {
        COSArray a=resolve(dest,new HashSet<>());
        int n=index(a);
        if(n<0||!retained.contains(n))return false;
        // Normalize numeric local destinations before page indexes change.
        a.set(0,pages.get(n).getCOSObject());
        return true;
    }
    private void sanitizeDestination(COSDictionary d,String k) throws IOException{
        COSBase b=get(d,k);if(b!=null&&!keepDestination(b))set(d,k,null);
    }
    private void rewriteNames() throws IOException{
        COSDictionary legacy=dict(get(catalog,"Dests"));
        if(legacy!=null)for(Map.Entry<String,COSBase> e:legacyNames.entrySet())
            if(!keepDestination(e.getValue()))set(legacy,e.getKey(),null);
        COSDictionary names=dict(get(catalog,"Names"));
        if(names==null||dict(get(names,"Dests"))==null)return;
        COSArray array=new COSArray();
        for(Map.Entry<String,COSBase> e:treeNames.entrySet()){
            check(stop);
            if(keepDestination(e.getValue())){
                array.add(new COSString(e.getKey()));array.add(e.getValue());
            }
        }
        // Preserve the actual destination values (including dictionary
        // wrappers) and all other trees in the catalog Names dictionary.
        COSDictionary tree=new COSDictionary();tree.setItem(key("Names"),array);
        set(names,"Dests",array.size()==0?null:tree);
    }
    private List<COSDictionary> actionList(COSBase b,int depth) throws IOException{
        check(stop);if(depth>128)throw new IOException("PDF action graph is too deep");
        if(b==null)return Collections.emptyList();
        if(b instanceof COSArray){
            List<COSDictionary> out=new ArrayList<>();
            COSArray a=(COSArray)b;
            for(int i=0;i<a.size();i++)out.addAll(actionList(a.getObject(i),depth+1));
            return out;
        }
        COSDictionary d=dict(b);
        if(d==null)throw new IOException("Invalid PDF action");
        List<COSDictionary> memo=actionMemo.get(d);
        if(memo!=null)return memo;
        if(!activeActions.add(d))throw new IOException("Cyclic PDF actions");
        try{
            List<COSDictionary> next=actionList(get(d,"Next"),depth+1);
            boolean local="GoTo".equals(name(get(d,"S")));
            List<COSDictionary> out;
            if(local&&!keepDestination(get(d,"D"))){
                // Only discard the invalid local jump; retain its other
                // actions in their existing execution order.
                out=next;
            }else{
                set(d,"Next",encodeActions(next));
                out=Collections.singletonList(d);
            }
            actionMemo.put(d,out);return out;
        }finally{activeActions.remove(d);}
    }
    private static COSBase encodeActions(List<COSDictionary> a){
        if(a.isEmpty())return null;
        if(a.size()==1)return a.get(0);
        COSArray out=new COSArray();for(COSDictionary d:a)out.add(d);return out;
    }
    private void sanitizeAction(COSDictionary owner,String k) throws IOException{
        COSBase old=get(owner,k);if(old==null)return;
        List<COSDictionary> valid=actionList(old,0);
        if(valid.isEmpty()){set(owner,k,null);return;}
        if(valid.size()==1){set(owner,k,valid.get(0));return;}
        // An /A or /OpenAction must be one action dictionary. Use a
        // shallow copy of the first action so shared actions elsewhere
        // do not acquire a different /Next chain.
        COSDictionary first=new COSDictionary();
        COSDictionary original=valid.get(0);
        for(COSName name:original.keySet())first.setItem(name,original.getItem(name));
        List<COSDictionary> rest=new ArrayList<>(actionList(get(original,"Next"),0));
        rest.addAll(valid.subList(1,valid.size()));
        set(first,"Next",encodeActions(rest));set(owner,k,first);
    }
    private void sanitizeAdditional(COSDictionary owner) throws IOException{
        COSDictionary aa=dict(get(owner,"AA"));
        if(aa!=null)for(COSName k:new ArrayList<>(aa.keySet()))sanitizeAction(aa,k.getName());
    }
    private void sanitizeOpen() throws IOException{
        COSBase b=get(catalog,"OpenAction");
        if(b instanceof COSDictionary)sanitizeAction(catalog,"OpenAction");
        else if(b!=null)sanitizeDestination(catalog,"OpenAction");
        sanitizeAdditional(catalog);
    }
    private List<PDOutlineItem> children(PDOutlineNode node) throws IOException{
        List<PDOutlineItem> out=new ArrayList<>();Set<COSDictionary> seen=identities();
        for(PDOutlineItem i=node.getFirstChild();i!=null;i=i.getNextSibling()){
            check(stop);if(!seen.add(i.getCOSObject()))throw new IOException("Cyclic PDF outline");
            out.add(i);
        }
        return out;
    }
    private void rebuildOutline(PDOutlineNode node,int depth) throws IOException{
        check(stop);
        COSDictionary d=node.getCOSObject();
        if(depth>128||!activeOutlines.add(d))throw new IOException("Cyclic or too deep PDF outline");
        try{
            List<PDOutlineItem> children=children(node);
            boolean open=node.isNodeOpen();
            for(String k:new String[]{"First","Last","Count"})set(d,k,null);
            for(PDOutlineItem i:children){
                COSDictionary child=i.getCOSObject();
                for(String k:new String[]{"Parent","Prev","Next"})set(child,k,null);
                boolean had=get(child,"Dest")!=null||get(child,"A")!=null;
                sanitizeDestination(child,"Dest");sanitizeAction(child,"A");sanitizeAdditional(child);
                rebuildOutline(i,depth+1);
                if(!had||get(child,"Dest")!=null||get(child,"A")!=null||i.getFirstChild()!=null)
                    node.addLast(i);
            }
            if(node.getFirstChild()!=null){if(open)node.openNode();else node.closeNode();}
        }finally{activeOutlines.remove(d);}
    }
    private void reconcilePages() throws IOException{
        for(int i=0;i<pages.size();i++){
            check(stop);if(!retained.contains(i))continue;
            PDPage page=pages.get(i);sanitizeAdditional(page.getCOSObject());
            List<PDAnnotation> out=new ArrayList<>();
            for(PDAnnotation annotation:page.getAnnotations()){
                COSDictionary d=annotation.getCOSObject();
                boolean had=get(d,"Dest")!=null||get(d,"A")!=null;
                sanitizeDestination(d,"Dest");sanitizeAction(d,"A");sanitizeAdditional(d);
                if(annotation instanceof PDAnnotationLink&&had&&get(d,"Dest")==null&&get(d,"A")==null)continue;
                // The annotation remains on this exact page object. Validate
                // a widget's existing placement before writing its /P entry.
                if(annotation instanceof PDAnnotationWidget)widgetPage((PDAnnotationWidget)annotation);
                annotation.setPage(page);out.add(annotation);
            }
            page.setAnnotations(out);
        }
    }
    private Integer widgetPage(PDAnnotationWidget w) throws IOException{
        Integer n=widgetPages.get(w.getCOSObject());
        COSBase p=get(w.getCOSObject(),"P");
        Integer explicit=indexes.get(dict(p));
        if(n!=null&&p!=null&&(explicit==null||!n.equals(explicit)))
            throw new IOException("Conflicting PDF widget page references");
        if(n!=null)return n;
        if(p!=null)return explicit==null?-1:explicit;
        return null; // unplaced/hidden field; not a removed page
    }
    private List<PDField> reconcileFields(List<PDField> fields,int depth) throws IOException{
        List<PDField> out=new ArrayList<>();
        for(PDField f:fields){
            check(stop);COSDictionary d=f.getCOSObject();
            if(depth>128||!activeFields.add(d))throw new IOException("Invalid PDF field tree");
            try{
                sanitizeAction(d,"A");sanitizeAdditional(d);
                if(f instanceof PDNonTerminalField){
                    PDNonTerminalField n=(PDNonTerminalField)f;
                    List<PDField> original=n.getChildren(),kept=reconcileFields(original,depth+1);
                    if(!original.isEmpty()&&kept.isEmpty()){removedFields.add(d);continue;}
                    if(original.size()!=kept.size())n.setChildren(kept);
                }else if(f instanceof PDTerminalField){
                    PDTerminalField t=(PDTerminalField)f;List<PDAnnotationWidget> original=t.getWidgets(),kept=new ArrayList<>();
                    for(PDAnnotationWidget w:original){
                        Integer page=widgetPage(w);
                        if(page!=null&&!retained.contains(page)){removedFields.add(w.getCOSObject());continue;}
                        if(page!=null)w.setPage(pages.get(page));
                        sanitizeAction(w.getCOSObject(),"A");sanitizeAdditional(w.getCOSObject());kept.add(w);
                    }
                    if(!original.isEmpty()&&kept.isEmpty()){removedFields.add(d);continue;}
                    if(original.size()!=kept.size())t.setWidgets(kept);
                }
                out.add(f);
            }finally{activeFields.remove(d);}
        }
        return out;
    }
    static void reconcile(PDDocument doc,List<PDPage> pages,Set<Integer> retained,AtomicBoolean stop) throws IOException{
        NexusPdfReferences r=new NexusPdfReferences(doc,pages,retained,stop);
        r.rewriteNames();r.sanitizeOpen();
        PDDocumentOutline outline=doc.getDocumentCatalog().getDocumentOutline();
        if(outline!=null)r.rebuildOutline(outline,0);
        r.reconcilePages();
        PDAcroForm form=doc.getDocumentCatalog().getAcroForm();
        if(form!=null){
            List<PDField> original=form.getFields(),kept=r.reconcileFields(original,0);
            if(original.size()!=kept.size())form.setFields(kept);
            COSBase b=get(form.getCOSObject(),"CO");
            if(b instanceof COSArray){
                COSArray a=(COSArray)b,out=new COSArray();
                for(int i=0;i<a.size();i++)if(!r.removedFields.contains(dict(a.getObject(i))))out.add(a.get(i));
                set(form.getCOSObject(),"CO",out.size()==0?null:out);
            }
        }
    }
    private void auditDestination(String path,COSBase b) throws IOException{
        if(b==null)return;COSArray a=resolve(b,new HashSet<>());int n=index(a);
        if(n<0)throw new IOException("Unresolved PDF local destination at "+path);
        StringBuilder s=new StringBuilder(path).append("=").append(n);
        for(int i=1;i<a.size();i++)s.append('|').append(String.valueOf(a.getObject(i)));
        audit.add(s.toString());
    }
    private void auditAction(String path,COSBase b,Set<COSDictionary> stack,int depth) throws IOException{
        check(stop);if(b==null)return;
        if(depth>128)throw new IOException("PDF action graph is too deep");
        if(b instanceof COSArray){
            COSArray a=(COSArray)b;for(int i=0;i<a.size();i++)auditAction(path+"/"+i,a.getObject(i),stack,depth+1);
            return;
        }
        COSDictionary d=dict(b);
        if(d==null||!stack.add(d))throw new IOException("Invalid PDF action graph");
        try{
            String kind=name(get(d,"S"));audit.add(path+" action="+kind);
            if("GoTo".equals(kind)){
                if(get(d,"D")==null)throw new IOException("Missing GoTo destination");
                auditDestination(path+"/D",get(d,"D"));
            }
            auditAction(path+"/Next",get(d,"Next"),stack,depth+1);
        }finally{stack.remove(d);}
    }
    private void auditOwner(String path,COSDictionary d) throws IOException{
        auditDestination(path+"/Dest",get(d,"Dest"));
        auditAction(path+"/A",get(d,"A"),identities(),0);
        COSDictionary aa=dict(get(d,"AA"));
        if(aa!=null){
            List<String> keys=new ArrayList<>();for(COSName k:aa.keySet())keys.add(k.getName());Collections.sort(keys);
            for(String k:keys)auditAction(path+"/AA/"+k,get(aa,k),identities(),0);
        }
    }
    private void auditOutline(String path,PDOutlineNode n,int depth) throws IOException{
        if(depth>128||!activeOutlines.add(n.getCOSObject()))throw new IOException("Invalid outline");
        try{
            int i=0;
            for(PDOutlineItem child:children(n)){
                String p=path+"/"+i++;
                audit.add(p+" title="+child.getTitle()+" open="+child.isNodeOpen());
                auditOwner(p,child.getCOSObject());auditOutline(p,child,depth+1);
            }
        }finally{activeOutlines.remove(n.getCOSObject());}
    }
    private void auditFields(String path,List<PDField> fields,int depth) throws IOException{
        if(depth>128)throw new IOException("Invalid field tree");
        for(int i=0;i<fields.size();i++){
            check(stop);PDField f=fields.get(i);
            if(!activeFields.add(f.getCOSObject()))throw new IOException("Cyclic field tree");
            try{
                String p=path+"/"+i; audit.add(p+" field="+f.getFullyQualifiedName());auditOwner(p,f.getCOSObject());
                if(f instanceof PDNonTerminalField)auditFields(p,((PDNonTerminalField)f).getChildren(),depth+1);
                else if(f instanceof PDTerminalField){
                    List<PDAnnotationWidget> w=((PDTerminalField)f).getWidgets();
                    for(int j=0;j<w.size();j++){
                        Integer page=widgetPage(w.get(j));
                        if(page!=null&&page<0)throw new IOException("Widget references absent page");
                        audit.add(p+"/widget/"+j+" page="+page);auditOwner(p+"/widget/"+j,w.get(j).getCOSObject());
                    }
                }
            }finally{activeFields.remove(f.getCOSObject());}
        }
    }
    static List<String> evidence(PDDocument doc,AtomicBoolean stop) throws IOException{
        List<PDPage> pages=new ArrayList<>();Set<Integer> all=new HashSet<>();
        for(int i=0;i<doc.getNumberOfPages();i++){check(stop);pages.add(doc.getPage(i));all.add(i);}
        NexusPdfReferences r=new NexusPdfReferences(doc,pages,all,stop);
        for(Map.Entry<String,COSBase> e:r.legacyNames.entrySet())r.auditDestination("Legacy/"+e.getKey(),e.getValue());
        for(Map.Entry<String,COSBase> e:r.treeNames.entrySet())r.auditDestination("Named/"+e.getKey(),e.getValue());
        COSBase open=get(r.catalog,"OpenAction");
        if(open instanceof COSDictionary)r.auditAction("OpenAction",open,identities(),0);
        else r.auditDestination("OpenAction",open);
        r.auditOwner("Catalog",r.catalog);
        PDDocumentOutline outline=doc.getDocumentCatalog().getDocumentOutline();
        if(outline!=null)r.auditOutline("Outline",outline,0);
        for(int i=0;i<pages.size();i++){
            check(stop);PDPage p=pages.get(i);r.auditOwner("Page/"+i,p.getCOSObject());
            List<PDAnnotation> a=p.getAnnotations();
            for(int j=0;j<a.size();j++)r.auditOwner("Page/"+i+"/Annotation/"+j,a.get(j).getCOSObject());
        }
        PDAcroForm form=doc.getDocumentCatalog().getAcroForm();
        if(form!=null)r.auditFields("Fields",form.getFields(),0);
        return r.audit;
    }
}
