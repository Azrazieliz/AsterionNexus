package com.openlocal.office.core;

import java.util.*;
import org.w3c.dom.*;

/** The same native workbook session serves browsing and editing. Formula
 * execution is intentionally delegated to a spreadsheet runtime; cached
 * results are invalidated when an independent edited workbook is saved. */
public final class XlsxSession {
    private static final String REL_NS="http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    private static final String STRICT_REL="http://purl.oclc.org/ooxml/officeDocument/relationships";
    private static final int MAX_ROWS=1_048_576,MAX_COLS=16_384,MAX_CELLS=200_000;
    private static final String XML="http://www.w3.org/XML/1998/namespace";
    private final ZipPackage pkg;
    private Document workbook,relationships;
    private final List<String> shared=new ArrayList<>();
    private final List<Sheet> sheets=new ArrayList<>();
    private int totalCells;
    private static final class Sheet{
        final String name,path;final Document doc;final Element data;
        final TreeMap<Integer,Element> rows=new TreeMap<>();
        final TreeMap<Long,Element> cells=new TreeMap<>();
        final List<Range> protectedFormulas=new ArrayList<>(),merges=new ArrayList<>();
        boolean changed,explicit;
        Sheet(String name,String path,Document doc){
            this.name=name;this.path=path;this.doc=doc;data=child(doc.getDocumentElement(),"sheetData");
        }
    }
    private record Range(int r0,int c0,int r1,int c1){
        boolean includes(int r,int c){return r>=r0&&r<=r1&&c>=c0&&c<=c1;}
    }
    public enum CellKind{TEXT,NUMBER,FORMULA,BOOLEAN,BLANK}
    public record CellEntry(int row,int column,String display,String formula){}
    public static final class SearchHit{
        public final int sheet,row,col;public final String value;
        SearchHit(int sheet,int row,int col,String value){this.sheet=sheet;this.row=row;this.col=col;this.value=value;}
    }
    private XlsxSession(ZipPackage pkg){this.pkg=pkg;}
    public static XlsxSession open(byte[] bytes)throws Exception{
        XlsxSession session=new XlsxSession(ZipPackage.read(bytes));session.load();return session;
    }
    private void load()throws Exception{
        byte[] strings=pkg.entries.get("xl/sharedStrings.xml");
        if(strings!=null){
            Element root=XmlUtil.parse(strings).getDocumentElement();
            for(Element si:children(root,"si")){
                if(shared.size()>=MAX_CELLS)throw new IllegalArgumentException("Shared string limit");
                shared.add(richText(si));
            }
        }
        workbook=XmlUtil.parse(pkg.get("xl/workbook.xml"));
        relationships=XmlUtil.parse(pkg.get("xl/_rels/workbook.xml.rels"));
        Map<String,Element> targets=new HashMap<>();
        for(Element relationship:children(relationships.getDocumentElement(),"Relationship")){
            String id=relationship.getAttribute("Id");
            if(id.isEmpty()||targets.put(id,relationship)!=null)
                throw new IllegalArgumentException("Duplicate workbook relationship");
        }
        Element ordered=child(workbook.getDocumentElement(),"sheets");
        if(ordered==null)throw new IllegalArgumentException("Missing worksheet list");
        Set<String> used=new HashSet<>();
        for(Element entry:children(ordered,"sheet")){
            interrupted();
            String id=entry.getAttributeNS(REL_NS,"id");
            if(id.isEmpty())id=entry.getAttributeNS(STRICT_REL,"id");
            if(id.isEmpty())id=entry.getAttribute("r:id");
            Element relationship=targets.get(id);
            if(relationship==null)throw new IllegalArgumentException("Missing worksheet relationship");
            if(!relationship.getAttribute("Type").endsWith("/worksheet"))continue;
            if("External".equalsIgnoreCase(relationship.getAttribute("TargetMode")))
                throw new IllegalArgumentException("External worksheet relationship");
            String path=resolveTarget(relationship.getAttribute("Target"));
            if(!used.add(path))throw new IllegalArgumentException("Repeated worksheet target");
            Sheet sheet=new Sheet(entry.getAttribute("name"),path,XmlUtil.parse(pkg.get(path)));
            if(sheet.data==null)throw new IllegalArgumentException("Worksheet data unavailable");
            index(sheet);sheets.add(sheet);
        }
    }
    private void index(Sheet sheet){
        int nextRow=0;
        for(Element row:children(sheet.data,"row")){
            interrupted();
            int r=row.hasAttribute("r")?positive(row.getAttribute("r"),MAX_ROWS)-1:nextRow;
            if(r<nextRow||sheet.rows.put(r,row)!=null)throw new IllegalArgumentException("Invalid worksheet row order");
            nextRow=r+1;int nextCol=0;
            for(Element cell:children(row,"c")){
                int c=nextCol;
                if(cell.hasAttribute("r")){
                    int[] rc=ref(cell.getAttribute("r"));
                    if(rc[0]!=r)throw new IllegalArgumentException("Cell belongs to a different row");
                    c=rc[1];
                }
                if(c<nextCol||c>=MAX_COLS||++totalCells>MAX_CELLS||
                    sheet.cells.put(key(r,c),cell)!=null)
                    throw new IllegalArgumentException("Duplicate, unordered or excessive worksheet cells");
                nextCol=c+1;
                Element f=child(cell,"f");
                if(f!=null&&Set.of("array","shared","dataTable").contains(f.getAttribute("t"))){
                    sheet.protectedFormulas.add(f.hasAttribute("ref")?range(f.getAttribute("ref")):new Range(r,c,r,c));
                }
            }
        }
        Element merges=child(sheet.doc.getDocumentElement(),"mergeCells");
        if(merges!=null)for(Element merge:children(merges,"mergeCell"))sheet.merges.add(range(merge.getAttribute("ref")));
    }
    public int sheetCount(){return sheets.size();}
    public String sheetName(int s){return sheets.get(s).name;}
    public int maxRow(int s){Sheet sheet=sheets.get(s);return sheet.cells.isEmpty()?0:(int)(sheet.cells.lastKey()>>>32)+1;}
    public int maxCol(int s){
        int max=0;for(long k:sheets.get(s).cells.keySet())max=Math.max(max,(int)k+1);return max;
    }
    public int cellCount(){return totalCells;}
    public List<CellEntry> entries(int s){
        List<CellEntry> out=new ArrayList<>();
        for(var entry:sheets.get(s).cells.entrySet()){
            Element cell=entry.getValue(),f=child(cell,"f");
            out.add(new CellEntry((int)(entry.getKey()>>>32),(int)(long)entry.getKey(),
                displayValue(cell),f==null?"":f.getTextContent()));
        }
        return out;
    }
    public List<SearchHit> search(String needle,int limit){
        String q=needle==null?"":needle.trim().toLowerCase(Locale.ROOT);
        if(q.isEmpty())return List.of();
        ArrayList<SearchHit> out=new ArrayList<>();int max=Math.max(1,limit);
        for(int s=0;s<sheets.size()&&out.size()<max;s++)for(var entry:sheets.get(s).cells.entrySet()){
            long k=entry.getKey();String value=editValue(entry.getValue());
            if(value.toLowerCase(Locale.ROOT).contains(q)){
                out.add(new SearchHit(s,(int)(k>>>32),(int)k,value));
                if(out.size()>=max)break;
            }
        }
        return out;
    }
    public String getDisplayValue(int s,int row,int col){return displayValue(find(s,row,col));}
    public String getEditValue(int s,int row,int col){return editValue(find(s,row,col));}
    public CellKind getCellKind(int s,int row,int col){
        Element c=find(s,row,col);
        if(c==null)return CellKind.BLANK;
        if(child(c,"f")!=null)return CellKind.FORMULA;
        String t=c.getAttribute("t");
        if("b".equals(t))return CellKind.BOOLEAN;
        if(Set.of("s","inlineStr","str","e","d").contains(t))return CellKind.TEXT;
        String value=text(c,"v");
        return value==null?CellKind.BLANK:CellKind.NUMBER;
    }
    public String getTypedEditValue(int s,int row,int col){
        if(getCellKind(s,row,col)==CellKind.BOOLEAN){
            String v=text(find(s,row,col),"v");
            if(!"0".equals(v)&&!"1".equals(v))throw new IllegalArgumentException("Invalid boolean cell");
            return "1".equals(v)?"TRUE":"FALSE";
        }
        return getEditValue(s,row,col);
    }
    public boolean canEditCell(int s,int row,int col){
        if(!pkg.editable()||row<0||row>=MAX_ROWS||col<0||col>=MAX_COLS)return false;
        Sheet sheet=sheets.get(s);
        for(Range range:sheet.protectedFormulas)if(range.includes(row,col))return false;
        for(Range range:sheet.merges)if(range.includes(row,col)&&(range.r0()!=row||range.c0()!=col))return false;
        return true;
    }
    public static String normalizeTyped(CellKind kind,String input){
        String v=input==null?"":input;
        if(!v.codePoints().allMatch(c->c==9||c==10||c==13||(c>=32&&c<=0xd7ff)||(c>=0xe000&&c<=0xfffd)||(c>=0x10000&&c<=0x10ffff)))
            throw new IllegalArgumentException("Cell contains invalid XML characters");
        return switch(kind){
            case BLANK->"";
            case TEXT->{if(v.length()>32767)throw new IllegalArgumentException("Cell text limit");yield v;}
            case BOOLEAN->{
                String b=v.trim().toUpperCase(Locale.ROOT);
                if(b.equals("1")||b.equals("TRUE"))yield "TRUE";
                if(b.equals("0")||b.equals("FALSE"))yield "FALSE";
                throw new IllegalArgumentException("Boolean requires TRUE or FALSE");
            }
            case NUMBER->{
                String n=v.trim();
                if(!n.matches("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?")||
                    !Double.isFinite(Double.parseDouble(n)))throw new IllegalArgumentException("Enter a finite decimal number");
                yield n;
            }
            case FORMULA->{
                String f=v.startsWith("=")?v:"="+v;
                if(f.length()<2||f.length()>8193||f.substring(1).isBlank())
                    throw new IllegalArgumentException("Enter a formula of at most 8192 characters");
                yield f;
            }
        };
    }
    /** Preserve legacy caller behavior but avoid treating codes such as 0012
     * or non-finite floating values as numbers. The editor uses typed edits. */
    public void setCell(int s,int row,int col,String input){
        String v=input==null?"":input;
        CellKind kind=CellKind.TEXT;
        if(v.startsWith("=")&&v.length()>1)kind=CellKind.FORMULA;
        else if(v.matches("[+-]?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?")){
            try{if(Double.isFinite(Double.parseDouble(v)))kind=CellKind.NUMBER;}catch(NumberFormatException ignored){}
        }
        setCellTyped(s,row,col,kind,v);
    }
    public void setCellTyped(int s,int row,int col,CellKind kind,String input){
        pkg.requireEditable();
        if(!canEditCell(s,row,col))throw new IllegalArgumentException("Cell is protected by a shared/array formula, merge or signed workbook");
        String v=normalizeTyped(kind,input);
        if(getCellKind(s,row,col)==kind&&getTypedEditValue(s,row,col).equals(v))return;
        Sheet sheet=sheets.get(s);Element c=find(s,row,col);
        if(c==null&&kind==CellKind.BLANK)return;
        if(c==null)c=ensureCell(sheet,row,col);
        for(String name:List.of("f","v","is"))for(Element e:children(c,name))c.removeChild(e);
        c.removeAttribute("t");
        switch(kind){
            case BLANK:break;
            case NUMBER:insertValue(c,element(c,"v"),v);break;
            case BOOLEAN:c.setAttribute("t","b");insertValue(c,element(c,"v"),v.equals("TRUE")?"1":"0");break;
            case FORMULA:insertValue(c,element(c,"f"),v.substring(1));break;
            case TEXT:
                c.setAttribute("t","inlineStr");Element inline=element(c,"is"),text=element(c,"t");
                text.setTextContent(v);
                if(!v.isEmpty()&&(Character.isWhitespace(v.charAt(0))||Character.isWhitespace(v.charAt(v.length()-1))))
                    text.setAttributeNS(XML,"xml:space","preserve");
                inline.appendChild(text);insertValue(c,inline,null);break;
        }
        sheet.changed=true;
    }
    private static void insertValue(Element cell,Element node,String value){
        if(value!=null)node.setTextContent(value);
        cell.insertBefore(node,child(cell,"extLst"));
    }
    private Element find(int s,int r,int c){return sheets.get(s).cells.get(key(r,c));}
    private String editValue(Element c){
        if(c==null)return "";Element f=child(c,"f");return f!=null?"="+f.getTextContent():displayValue(c);
    }
    private String displayValue(Element c){
        if(c==null)return "";
        String t=c.getAttribute("t");
        if("inlineStr".equals(t)){Element inline=child(c,"is");return inline==null?"":richText(inline);}
        String v=text(c,"v");
        if("s".equals(t)&&v!=null){
            int n;
            try{n=Integer.parseInt(v);}catch(NumberFormatException invalid){throw new IllegalArgumentException("Invalid shared string index");}
            if(n<0||n>=shared.size())throw new IllegalArgumentException("Shared string index outside workbook");
            return shared.get(n);
        }
        if("b".equals(t)&&v!=null){
            if(!v.equals("0")&&!v.equals("1"))throw new IllegalArgumentException("Invalid boolean value");
            return v.equals("1")?"TRUE":"FALSE";
        }
        return v==null?"":v;
    }
    private static String richText(Element parent){
        StringBuilder text=new StringBuilder();String ns=parent.getNamespaceURI();
        NodeList all=parent.getElementsByTagNameNS(ns,"t");
        for(int i=0;i<all.getLength();i++){
            Node n=all.item(i);boolean phonetic=false;
            for(Node a=n.getParentNode();a!=null&&a!=parent;a=a.getParentNode())if("rPh".equals(a.getLocalName())){phonetic=true;break;}
            if(!phonetic)text.append(n.getTextContent());
            if(text.length()>32767)throw new IllegalArgumentException("Cell text limit");
        }
        return text.toString();
    }
    private Element ensureCell(Sheet sheet,int row,int col){
        if(totalCells>=MAX_CELLS)throw new IllegalArgumentException("Workbook cell budget exceeded");
        if(!sheet.explicit){
            // Inserting before implicitly numbered rows/cells must not shift
            // any existing cell to a different address.
            for(var entry:sheet.rows.entrySet())entry.getValue().setAttribute("r",Integer.toString(entry.getKey()+1));
            for(var entry:sheet.cells.entrySet())entry.getValue().setAttribute("r",cellRef((int)(entry.getKey()>>>32),(int)(long)entry.getKey()));
            sheet.explicit=true;
        }
        Element target=sheet.rows.get(row);
        if(target==null){
            target=element(sheet.data,"row");target.setAttribute("r",Integer.toString(row+1));
            var later=sheet.rows.higherEntry(row);sheet.data.insertBefore(target,later==null?null:later.getValue());
            sheet.rows.put(row,target);
        }
        Element c=element(target,"c");c.setAttribute("r",cellRef(row,col));
        var later=sheet.cells.higherEntry(key(row,col));
        Node before=later!=null&&(int)(later.getKey()>>>32)==row?later.getValue():child(target,"extLst");
        target.insertBefore(c,before);target.removeAttribute("spans");
        sheet.cells.put(key(row,col),c);totalCells++;
        Element dim=child(sheet.doc.getDocumentElement(),"dimension");
        if(dim!=null){
            int minR=MAX_ROWS,minC=MAX_COLS,maxR=0,maxC=0;
            for(long k:sheet.cells.keySet()){int r=(int)(k>>>32),cc=(int)k;minR=Math.min(minR,r);maxR=Math.max(maxR,r);minC=Math.min(minC,cc);maxC=Math.max(maxC,cc);}
            String start=cellRef(minR,minC),end=cellRef(maxR,maxC);
            dim.setAttribute("ref",start.equals(end)?start:start+":"+end);
        }
        return c;
    }
    public byte[] serialize()throws Exception{
        if(sheets.stream().anyMatch(s->s.changed)){
            pkg.requireEditable();
            // The dependency graph can cross worksheets. Remove stale
            // formula caches and the old calculation chain, preserving formulas.
            for(Sheet sheet:sheets){
                for(Element c:sheet.cells.values())if(child(c,"f")!=null){
                    Element cache=child(c,"v");
                    if(cache!=null){c.removeChild(cache);c.removeAttribute("t");sheet.changed=true;}
                }
                if(sheet.changed)pkg.entries.put(sheet.path,XmlUtil.bytes(sheet.doc));
            }
            Element root=workbook.getDocumentElement(),calc=child(root,"calcPr");
            if(calc==null){
                calc=element(root,"calcPr");Node before=null;
                for(Element e:children(root,null))if(Set.of("oleSize","customWorkbookViews","pivotCaches","smartTagPr","smartTagTypes",
                    "webPublishing","fileRecoveryPr","webPublishObjects","extLst").contains(e.getLocalName())){before=e;break;}
                root.insertBefore(calc,before);
            }
            calc.setAttribute("fullCalcOnLoad","1");calc.setAttribute("forceFullCalc","1");
            pkg.entries.put("xl/workbook.xml",XmlUtil.bytes(workbook));
            Set<String> chain=new HashSet<>();chain.add("xl/calcChain.xml");
            Element relRoot=relationships.getDocumentElement();
            boolean relChanged=false;
            for(Element e:children(relRoot,"Relationship"))if(e.getAttribute("Type").endsWith("/calcChain")){
                if(!"External".equalsIgnoreCase(e.getAttribute("TargetMode")))chain.add(resolveTarget(e.getAttribute("Target")));
                relRoot.removeChild(e);relChanged=true;
            }
            if(relChanged)pkg.entries.put("xl/_rels/workbook.xml.rels",XmlUtil.bytes(relationships));
            boolean removed=false;
            for(String part:chain)removed|=pkg.entries.remove(part)!=null;
            if(removed||relChanged){
                Document contentTypes=XmlUtil.parse(pkg.get("[Content_Types].xml"));
                Element types=contentTypes.getDocumentElement();
                for(Element e:children(types,"Override"))if(chain.contains(e.getAttribute("PartName").replaceFirst("^/","")))types.removeChild(e);
                pkg.entries.put("[Content_Types].xml",XmlUtil.bytes(contentTypes));
            }
        }
        return pkg.write();
    }
    private static List<Element> children(Element parent,String local){
        ArrayList<Element> out=new ArrayList<>();
        for(Node n=parent.getFirstChild();n!=null;n=n.getNextSibling())if(n instanceof Element e&&
            Objects.equals(e.getNamespaceURI(),parent.getNamespaceURI())&&(local==null||local.equals(e.getLocalName())))out.add(e);
        return out;
    }
    private static Element child(Element parent,String local){
        if(parent==null)return null;
        for(Node n=parent.getFirstChild();n!=null;n=n.getNextSibling())if(n instanceof Element e&&
            Objects.equals(e.getNamespaceURI(),parent.getNamespaceURI())&&local.equals(e.getLocalName()))return e;
        return null;
    }
    private static String text(Element parent,String local){Element e=child(parent,local);return e==null?null:e.getTextContent();}
    private static Element element(Element context,String local){
        String prefix=context.getPrefix();
        return context.getOwnerDocument().createElementNS(context.getNamespaceURI(),prefix==null?local:prefix+":"+local);
    }
    private static long key(int row,int col){return ((long)row<<32)|(col&0xffffffffL);}
    private static int positive(String s,int max){
        if(!s.matches("[1-9][0-9]{0,6}"))throw new IllegalArgumentException("Invalid worksheet coordinate");
        int value=Integer.parseInt(s);if(value>max)throw new IllegalArgumentException("Worksheet coordinate outside limits");
        return value;
    }
    private static int[] ref(String raw){
        String r=raw.replace("$","");
        if(!r.matches("[A-Z]{1,3}[1-9][0-9]{0,6}"))throw new IllegalArgumentException("Invalid cell reference");
        int i=0,col=0;while(i<r.length()&&r.charAt(i)>='A'&&r.charAt(i)<='Z')col=col*26+(r.charAt(i++)-'A'+1);
        if(col>MAX_COLS)throw new IllegalArgumentException("Worksheet column limit");
        return new int[]{positive(r.substring(i),MAX_ROWS)-1,col-1};
    }
    private static Range range(String value){
        String[] parts=value.split(":",-1);
        if(parts.length<1||parts.length>2)throw new IllegalArgumentException("Unsupported worksheet range");
        int[] a=ref(parts[0]),b=parts.length==1?a:ref(parts[1]);
        if(a[0]>b[0]||a[1]>b[1])throw new IllegalArgumentException("Invalid worksheet range");
        return new Range(a[0],a[1],b[0],b[1]);
    }
    private static String cellRef(int row,int col){
        StringBuilder b=new StringBuilder();for(int c=col+1;c>0;){c--;b.append((char)('A'+c%26));c/=26;}
        return b.reverse().append(row+1).toString();
    }
    private static String resolveTarget(String target){
        if(target.isEmpty()||target.indexOf('\\')>=0||target.indexOf(':')>=0||target.contains("?")||target.contains("#"))
            throw new IllegalArgumentException("Invalid workbook package target");
        ArrayDeque<String> parts=new ArrayDeque<>();
        if(!target.startsWith("/"))parts.add("xl");
        for(String part:target.split("/")){
            if(part.isEmpty()||part.equals("."))continue;
            if(part.equals("..")){if(parts.isEmpty())throw new IllegalArgumentException("Workbook target escapes package");parts.removeLast();}
            else parts.add(part);
        }
        return String.join("/",parts);
    }
    private static void interrupted(){if(Thread.currentThread().isInterrupted())throw new java.util.concurrent.CancellationException("Workbook opening cancelled");}
}
