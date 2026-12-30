package com.openlocal.office.core;

import java.util.*;
import org.w3c.dom.*;

/**
 * Faithful, read-only DOCX flow: renders Word body blocks in their actual order.
 * A table is ONE structural block, not its paragraphs scattered into the text.
 * Uses bounded windows and escaped, internally generated HTML; preserves the
 * existing editable DocxSession without modifying or rewriting its source.
 */
public final class RichDocxPreview {
    public static final int MAX_BLOCKS=75_000,BLOCKS_PER_PAGE=36;
    private static final int TABLE_DEPTH=5;
    private static final String W="http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private static final String R="http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    private static final String A="http://schemas.openxmlformats.org/drawingml/2006/main";
    private final ZipPackage pkg;
    /** A projected preview cannot be serialized or used as a DocxSession.
     * Image tokens are supplied by the active reader, never by Word XML. */
    interface Projection {
        byte[] xml(String name)throws java.io.IOException;
        String imageToken(String path,String mime);
    }
    private final Projection projection;
    private final ArrayList<Element> blocks=new ArrayList<>();
    private final int[] previous;
    private final Map<String,String> images=new HashMap<>();
    private final Map<String,String> numberFormats=new HashMap<>();

    /** Word translation and preview use the same strict UTF decoding, DTD
     * rejection before DOM construction and mandatory rejecting resolver.
     * No fallback to an unguarded parser on a vendor-specific SAX error. */
    public static Document parsePart(byte[] bytes)throws Exception{
        return XmlUtil.parse(bytes);
    }
    public static boolean fitsCompletePackage(int members,long expanded){
        return members>0&&members<=ZipPackage.MAX_ENTRIES&&expanded>0&&
            expanded<=ZipPackage.DEFAULT_MAX_UNCOMPRESSED_BYTES;
    }

    private RichDocxPreview(byte[] bytes)throws Exception{
        this(ZipPackage.read(bytes),null);
    }
    RichDocxPreview(Projection source)throws Exception{
        this(null,Objects.requireNonNull(source));
    }
    /** Block-stream renderer uses the same paragraph/table/inline and list
     * semantics as the established complete-package reader. Metadata maps
     * originate in independently verified streamed relationship XML. */
    RichDocxPreview(Projection source,Map<String,String> imagePaths,Map<String,String> formats){
        pkg=null;projection=Objects.requireNonNull(source);previous=new int[0];images.putAll(imagePaths);numberFormats.putAll(formats);
    }
    String streamBlock(Element part,Map<String,Integer> counters){
        String key="p".equals(part.getLocalName())?listKey(part):null;
        int before=key==null?0:counters.getOrDefault(key,0);String html=block(part,counters);
        // Complete-package random access counts a deliberately blank numbered
        // paragraph in its prefix. Keep the streamed list ordinal identical.
        if(key!=null&&counters.getOrDefault(key,0)==before)counters.put(key,before+1);
        return html;
    }
    /** Exact visible cell paragraph semantics for a streamed table. */
    String streamCellParagraph(Element paragraph){return paragraph(paragraph,new HashMap<>(),true);}
    static boolean streamTableDepthAllowed(int depth){return depth<=TABLE_DEPTH;}
    private byte[] xml(String name)throws java.io.IOException{
        return pkg==null?projection.xml(name):pkg.entries.get(name);
    }
    private RichDocxPreview(ZipPackage pkg,Projection source)throws Exception{
        this.pkg=pkg;projection=source;
        byte[] data=xml("word/document.xml");
        if(data==null)throw new IllegalArgumentException("DOCX has no document body");
        Document document=parsePart(data);
        NodeList bodies=document.getElementsByTagNameNS(W,"body");
        if(bodies.getLength()==0)throw new IllegalArgumentException("DOCX has no Word body");
        gather((Element)bodies.item(0),blocks);
        if(blocks.size()>MAX_BLOCKS)throw new IllegalArgumentException("DOCX exceeds paragraph preview limit");
        // A random jump and a sequential scan must share the same list
        // counters without walking the whole prefix on every 36-block page.
        previous=new int[blocks.size()];
        Map<String,Integer> values=new HashMap<>();
        for(int i=0;i<blocks.size();i++){
            if((i&255)==0&&Thread.currentThread().isInterrupted())
                throw new java.io.InterruptedIOException("Document preview cancelled");
            Element block=blocks.get(i);
            if(!"p".equals(block.getLocalName()))continue;
            String key=listKey(block);
            if(key!=null){
                previous[i]=values.getOrDefault(key,0);
                values.put(key,previous[i]+1);
            }
        }
        byte[] rels=xml("word/_rels/document.xml.rels");
        if(rels!=null){
            Document relations=XmlUtil.parse(rels);
            NodeList items=relations.getElementsByTagName("Relationship");
            for(int i=0;i<items.getLength();i++){
                Element rel=(Element)items.item(i);
                if("External".equalsIgnoreCase(rel.getAttribute("TargetMode")))continue;
                String id=rel.getAttribute("Id"),target=rel.getAttribute("Target");
                if(id.isEmpty()||target.isEmpty())continue;
                String path=target.startsWith("/")?target.substring(1):"word/"+target;
                path=path.replace("word/../","").replace("word/./","word/");
                if(path.startsWith("word/media/")&&!path.contains(".."))images.put(id,path);
            }
        }
        byte[] numbering=xml("word/numbering.xml");
        if(numbering!=null){
            Document numberingDoc=XmlUtil.parse(numbering);
            Map<String,String> abstractFormats=new HashMap<>(),numAbstract=new HashMap<>();
            NodeList abstractNodes=numberingDoc.getElementsByTagNameNS(W,"abstractNum");
            for(int i=0;i<abstractNodes.getLength();i++){
                Element abstractNode=(Element)abstractNodes.item(i);
                String id=abstractNode.getAttributeNS(W,"abstractNumId");
                for(Element lvl:direct(abstractNode,"lvl")){
                    String index=lvl.getAttributeNS(W,"ilvl");
                    Element fmt=first(lvl,"numFmt");
                    if(fmt!=null)abstractFormats.put(id+":"+index,fmt.getAttributeNS(W,"val"));
                }
            }
            NodeList nums=numberingDoc.getElementsByTagNameNS(W,"num");
            for(int i=0;i<nums.getLength();i++){
                Element num=(Element)nums.item(i);
                Element aid=first(num,"abstractNumId");
                if(aid!=null)numAbstract.put(num.getAttributeNS(W,"numId"),aid.getAttributeNS(W,"val"));
            }
            for(Map.Entry<String,String> n:numAbstract.entrySet())
                for(int lvl=0;lvl<9;lvl++)
                    numberFormats.put(n.getKey()+":"+lvl,
                        abstractFormats.getOrDefault(n.getValue()+":"+lvl,"bullet"));
        }
    }

    /** Total top-level paragraphs/tables in true document order, not nested p count. */
    public static int blockCount(byte[] bytes)throws Exception{
        return new RichDocxPreview(bytes).blocks.size();
    }

    /** Search the complete logical document, not merely a loaded screenful. */
    public static int find(byte[] bytes,String query,int from)throws Exception {
        if(query==null||query.isBlank())return -1;
        String needle=query.trim().toLowerCase(Locale.ROOT);
        if(needle.length()>128)return -1;
        RichDocxPreview doc=new RichDocxPreview(bytes);
        int size=doc.blocks.size();
        for(int offset=0;offset<size;offset++){
            int index=(Math.max(0,from)+offset)%size;
            NodeList runs=doc.blocks.get(index).getElementsByTagNameNS(W,"t");
            StringBuilder value=new StringBuilder();
            for(int i=0;i<runs.getLength();i++)value.append(runs.item(i).getTextContent());
            if(value.toString().toLowerCase(Locale.ROOT).contains(needle))return index;
        }
        return -1;
    }

    /** Stable bounded ordered blocks. Each item is [blockIndex,safeMarkup]. */
    public static String window(byte[] bytes,int start,int count)throws Exception{
        return new RichDocxPreview(bytes).window(start,count);
    }

    int blockCount(){return blocks.size();}
    String window(int start,int count)throws java.io.IOException{
        int from=Math.min(blocks.size(),Math.max(0,start)),to=Math.min(blocks.size(),from+Math.max(0,Math.min(BLOCKS_PER_PAGE,count)));
        Map<String,Integer> numbers=new HashMap<>();
        StringBuilder output=new StringBuilder("[");
        for(int i=from;i<to;i++){
            if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("Document preview cancelled");
            if(i>from)output.append(',');
            Element part=blocks.get(i);
            if("p".equals(part.getLocalName())){
                String key=listKey(part);
                if(key!=null)numbers.put(key,previous[i]);
            }
            String html=block(part,numbers);
            output.append('[').append(i).append(',')
                .append(UniversalReader.quote(html)).append(']');
        }
        return output.append(']').toString();
    }

    private static void gather(Element parent,List<Element> blocks){
        for(Node n=parent.getFirstChild();n!=null;n=n.getNextSibling()){
            if(!(n instanceof Element))continue;
            Element e=(Element)n;
            if(W.equals(e.getNamespaceURI())&&
               ("p".equals(e.getLocalName())||"tbl".equals(e.getLocalName()))) {
                blocks.add(e);
            } else if(W.equals(e.getNamespaceURI())&&
                      ("sdt".equals(e.getLocalName())||"sdtContent".equals(e.getLocalName())||
                       "customXml".equals(e.getLocalName())||"ins".equals(e.getLocalName()))) {
                gather(e,blocks);
            }
        }
    }

    /** Capture a paragraph's actual visible top-level block. Paragraph
     * ordinals are not block ordinals: a whole table is a single block.
     * Do not infer anchors for a textbox, unsupported wrapper, unrendered
     * deeply nested table, or document without a unique readable body. */
    public static final class BodyOrder {
        private final IdentityHashMap<Element,Integer> order=new IdentityHashMap<>();
        public BodyOrder(Document doc){
            NodeList bodies=doc.getElementsByTagNameNS(W,"body");
            if(bodies.getLength()!=1)return;
            List<Element> visible=new ArrayList<>();
            gather((Element)bodies.item(0),visible);
            if(visible.size()>MAX_BLOCKS)return;
            for(int i=0;i<visible.size();i++)order.put(visible.get(i),i);
        }
        public int size(){return order.size();}
        public int block(Element paragraph){
            if(!W.equals(paragraph.getNamespaceURI())||!"p".equals(paragraph.getLocalName()))return -1;
            Element at=paragraph;
            for(int depth=0;depth<=TABLE_DEPTH+1;depth++){
                Integer index=order.get(at);
                if(index!=null)return index;
                for(String path:new String[]{"tc","tr","tbl"}){
                    if(!(at.getParentNode() instanceof Element parent)||
                        !W.equals(parent.getNamespaceURI())||!path.equals(parent.getLocalName()))return -1;
                    at=parent;
                }
            }
            return -1;
        }
    }

    private String block(Element e,Map<String,Integer> counters){
        if("tbl".equals(e.getLocalName()))return table(e,0);
        return paragraph(e,counters,false);
    }

    private String listKey(Element p){
        Element pr=first(p,"pPr");
        if(pr==null)return null;
        Element numPr=first(pr,"numPr");
        if(numPr==null)return null;
        Element id=first(numPr,"numId");
        if(id==null)return null;
        Element level=first(numPr,"ilvl");
        String val=id.getAttributeNS(W,"val");
        if(val.isEmpty()||"0".equals(val))return null;
        int depth=Math.max(0,Math.min(8,intAttr(level,"val",0)));
        return val+":"+depth;
    }

    private String paragraph(Element p,Map<String,Integer> counters,boolean inCell){
        Element pr=first(p,"pPr"),ps=pr==null?null:first(pr,"pStyle");
        String style=ps==null?"":ps.getAttributeNS(W,"val").toLowerCase(Locale.ROOT);
        String kind="p";
        if(style.contains("title")||style.equals("titre"))kind="h1";
        else if(style.matches(".*(?:heading|titre)[ _-]*1$"))kind="h2";
        else if(style.matches(".*(?:heading|titre)[ _-]*2$"))kind="h3";
        else if(style.matches(".*(?:heading|titre)[ _-]*[3-9]$"))kind="h4";
        Element outline=pr==null?null:first(pr,"outlineLvl");
        int level=intAttr(outline,"val",-1);
        if(level>=0&&level<=2)kind=level==0?"h2":level==1?"h3":"h4";
        String key=listKey(p);
        StringBuilder out=new StringBuilder();
        String cls=key==null?"fg-docx-p":"fg-docx-listitem";
        if(style.contains("quote")||style.contains("citation"))cls+=" fg-docx-quote";
        if(inCell)cls+=" fg-docx-cell-p";
        StringBuilder body=new StringBuilder();
        for(Node n=p.getFirstChild();n!=null;n=n.getNextSibling())inline(n,body);
        if(body.toString().trim().isEmpty()){
            // Keep real deliberate blank lines, but make them small and unobtrusive.
            return "<p class=\"fg-docx-blank\" aria-hidden=\"true\"></p>";
        }
        out.append('<').append(kind).append(" class=\"").append(cls).append("\"");
        StringBuilder css=new StringBuilder();
        if(pr!=null){
            Element jc=first(pr,"jc");
            String align=jc==null?"":jc.getAttributeNS(W,"val");
            if(align.equals("center")||align.equals("right")||align.equals("both"))
                css.append("text-align:").append(align.equals("both")?"justify":align).append(';');
            Element spacing=first(pr,"spacing");
            if(spacing!=null){
                int before=intAttr(spacing,"before",-1),after=intAttr(spacing,"after",-1);
                if(before>=0)css.append("margin-top:").append(Math.min(36,before/15)).append("px;");
                if(after>=0)css.append("margin-bottom:").append(Math.min(32,after/15)).append("px;");
            }
        }
        if(key!=null){
            int depth=Integer.parseInt(key.substring(key.indexOf(':')+1));
            css.append("margin-left:").append(Math.min(96,depth*16+12)).append("px;");
        }
        if(css.length()>0)out.append(" style=\"").append(css).append("\"");
        out.append('>');
        if(key!=null){
            int value=counters.getOrDefault(key,0)+1;
            counters.put(key,value);
            String format=numberFormats.getOrDefault(key,style.contains("number")?"decimal":"bullet");
            String marker=numberLabel(format,value);
            out.append("<span class=\"fg-docx-marker\" aria-hidden=\"true\">").append(escape(marker)).append("</span>");
        }
        out.append(body);
        out.append("</").append(kind).append('>');
        return out.toString();
    }

    private String numberLabel(String format,int value){
        switch(format){
            case "decimal":return value+".";
            case "lowerLetter":return String.valueOf((char)('a'+(value-1)%26))+".";
            case "upperLetter":return String.valueOf((char)('A'+(value-1)%26))+".";
            case "lowerRoman":return roman(value).toLowerCase(Locale.ROOT)+".";
            case "upperRoman":return roman(value)+".";
            default:return "•";
        }
    }

    private static String roman(int n){
        int[] values={1000,900,500,400,100,90,50,40,10,9,5,4,1};
        String[] labels={"M","CM","D","CD","C","XC","L","XL","X","IX","V","IV","I"};
        StringBuilder s=new StringBuilder();
        int remaining=Math.min(n,9999);
        for(int i=0;i<values.length;i++)while(remaining>=values[i]){
            remaining-=values[i];s.append(labels[i]);
        }
        return s.toString();
    }

    private String table(Element t,int depth){
        if(depth>TABLE_DEPTH)return "<p>[Nested table exceeds preview depth]</p>";
        StringBuilder out=new StringBuilder("<div class=\"fg-docx-table-scroll\"><table class=\"fg-docx-table\"><tbody>");
        for(Element row:direct(t,"tr")){
            out.append("<tr>");
            for(Element cell:direct(row,"tc")){
                Element properties=first(cell,"tcPr"),span=properties==null?null:first(properties,"gridSpan");
                int colspan=Math.max(1,intAttr(span,"val",1));
                // HTML's table-cell colspan representation admits at most
                // 1000. Do not silently reduce a valid wider Word span to
                // the former arbitrary 24-column preview value.
                if(colspan>1000)throw new IllegalArgumentException("Word cell span exceeds HTML table representation");
                out.append("<td");
                if(colspan>1)out.append(" colspan=\"").append(colspan).append('"');
                out.append('>');
                boolean any=false;
                for(Node n=cell.getFirstChild();n!=null;n=n.getNextSibling()){
                    if(!(n instanceof Element)||!W.equals(n.getNamespaceURI()))continue;
                    Element e=(Element)n;
                    if("p".equals(e.getLocalName())){
                        out.append(paragraph(e,new HashMap<>(),true));any=true;
                    } else if("tbl".equals(e.getLocalName())){
                        out.append(table(e,depth+1));any=true;
                    }
                }
                if(!any)out.append("&nbsp;");
                out.append("</td>");
            }
            out.append("</tr>");
        }
        return out.append("</tbody></table></div>").toString();
    }

    private void inline(Node node,StringBuilder out){
        if(!(node instanceof Element))return;
        Element e=(Element)node;
        String local=e.getLocalName(),ns=e.getNamespaceURI();
        if(W.equals(ns)){
            if("pPr".equals(local)||"rPr".equals(local)||"instrText".equals(local)||
               "delText".equals(local)||"del".equals(local)||"fldChar".equals(local))return;
            if("t".equals(local)){out.append(escape(e.getTextContent()));return;}
            if("tab".equals(local)){out.append("&#9;");return;}
            if("br".equals(local)||"cr".equals(local)){out.append("<br>");return;}
            if("noBreakHyphen".equals(local)){out.append("&#8209;");return;}
            if("softHyphen".equals(local)){out.append("&shy;");return;}
            if("r".equals(local)){
                Element pr=first(e,"rPr");
                boolean bold=enabled(pr,"b"),italic=enabled(pr,"i"),
                    under=enabled(pr,"u"),strike=enabled(pr,"strike");
                Element sup=pr==null?null:first(pr,"vertAlign");
                String vertical=sup==null?"":sup.getAttributeNS(W,"val");
                if(bold)out.append("<strong>");
                if(italic)out.append("<em>");
                if(under)out.append("<u>");
                if(strike)out.append("<s>");
                if(vertical.equals("superscript"))out.append("<sup>");
                if(vertical.equals("subscript"))out.append("<sub>");
                for(Node n=e.getFirstChild();n!=null;n=n.getNextSibling())inline(n,out);
                if(vertical.equals("subscript"))out.append("</sub>");
                if(vertical.equals("superscript"))out.append("</sup>");
                if(strike)out.append("</s>");
                if(under)out.append("</u>");
                if(italic)out.append("</em>");
                if(bold)out.append("</strong>");
                return;
            }
            if("hyperlink".equals(local)){
                out.append("<span class=\"fg-docx-link\">");
                for(Node n=e.getFirstChild();n!=null;n=n.getNextSibling())inline(n,out);
                out.append("</span>");
                return;
            }
            if("drawing".equals(local)){embeddedImages(e,out);return;}
        }
        for(Node n=e.getFirstChild();n!=null;n=n.getNextSibling())inline(n,out);
    }

    private void embeddedImages(Element e,StringBuilder out){
        NodeList blips=e.getElementsByTagNameNS(A,"blip");
        for(int i=0;i<blips.getLength();i++){
            Element blip=(Element)blips.item(i);
            String path=images.get(blip.getAttributeNS(R,"embed"));
            if(path==null)continue;
            String ext=path.substring(path.lastIndexOf('.')+1).toLowerCase(Locale.ROOT);
            String mime=ext.equals("jpg")||ext.equals("jpeg")?"image/jpeg":
                ext.equals("png")?"image/png":ext.equals("gif")?"image/gif":
                ext.equals("webp")?"image/webp":"";
            if(mime.isEmpty())continue;
            if(projection!=null){
                String token=projection.imageToken(path,mime);
                if(token==null)out.append("<span class=\"fg-docx-image-fallback\">[Embedded image unavailable in preview]</span>");
                else out.append("<img loading=\"lazy\" alt=\"Document image\" src=\"https://fg-assets.invalid/word/")
                    .append(escape(token)).append("\">");
                continue;
            }
            byte[] image=pkg.entries.get(path);
            if(image==null||image.length>2_000_000){
                out.append("<span class=\"fg-docx-image-fallback\">[Embedded image too large to preview]</span>");
                continue;
            }
            out.append("<img loading=\"lazy\" alt=\"Document image\" src=\"data:")
                .append(mime).append(";base64,")
                .append(java.util.Base64.getEncoder().encodeToString(image)).append("\">");
        }
    }

    private static boolean enabled(Element parent,String local){
        Element element=parent==null?null:first(parent,local);
        if(element==null)return false;
        String value=element.getAttributeNS(W,"val");
        return !value.equals("0")&&!value.equalsIgnoreCase("false")&&
            !value.equalsIgnoreCase("none");
    }

    private static int intAttr(Element element,String local,int fallback){
        if(element==null)return fallback;
        try{return Integer.parseInt(element.getAttributeNS(W,local));}
        catch(Exception ignored){return fallback;}
    }

    private static Element first(Element parent,String local){
        if(parent==null)return null;
        for(Node n=parent.getFirstChild();n!=null;n=n.getNextSibling())
            if(n instanceof Element && W.equals(n.getNamespaceURI()) && local.equals(n.getLocalName()))
                return (Element)n;
        return null;
    }

    private static List<Element> direct(Element parent,String local){
        List<Element> out=new ArrayList<>();
        for(Node n=parent.getFirstChild();n!=null;n=n.getNextSibling())
            if(n instanceof Element && W.equals(n.getNamespaceURI()) && local.equals(n.getLocalName()))
                out.add((Element)n);
        return out;
    }

    private static String escape(String raw){
        return raw.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;")
            .replace("\"","&quot;").replace("'","&#39;");
    }
}
