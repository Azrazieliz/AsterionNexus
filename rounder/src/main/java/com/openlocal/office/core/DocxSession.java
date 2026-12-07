package com.openlocal.office.core;

import java.util.*;
import org.w3c.dom.*;

/** Edits real Word text/control nodes. Existing formatting, relationships,
 * drawing anchors, nested paragraphs and non-document ZIP parts survive. */
public final class DocxSession {
    private static final String W="http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private static final String STRICT="http://purl.oclc.org/ooxml/wordprocessingml/main";
    private static final String XML="http://www.w3.org/XML/1998/namespace";
    private static final Set<String> PROTECTED=Set.of("del","moveFrom","ins","moveTo","fldSimple","fldChar","instrText","sdt");
    private static final long ALIGNMENT_BUDGET=2_000_000L;
    private final ZipPackage pkg;
    private final Document document;
    private final List<Element> paragraphs=new ArrayList<>();
    private boolean changed;

    private DocxSession(ZipPackage pkg,Document document){
        this.pkg=pkg;this.document=document;
        NodeList all=document.getElementsByTagNameNS("*","p");
        for(int i=0;i<all.getLength();i++)if(word(all.item(i)))paragraphs.add((Element)all.item(i));
    }
    public static DocxSession open(byte[] bytes)throws Exception{
        ZipPackage pkg=ZipPackage.read(bytes);
        return new DocxSession(pkg,XmlUtil.parse(pkg.get("word/document.xml")));
    }
    public int paragraphCount(){return paragraphs.size();}
    private static boolean word(Node n){return W.equals(n.getNamespaceURI())||STRICT.equals(n.getNamespaceURI());}
    private static boolean is(Node n,String name){return word(n)&&name.equals(n.getLocalName());}
    private static Element parentParagraph(Node n){
        for(Node a=n.getParentNode();a!=null;a=a.getParentNode())if(is(a,"p"))return (Element)a;
        return null;
    }
    private record Token(Element node,Element run,String text,Node scope){}
    private List<Token> tokens(Element paragraph){
        List<Token> result=new ArrayList<>();
        collect(paragraph,paragraph,result,paragraph);
        return result;
    }
    private void collect(Element paragraph,Node parent,List<Token> result,Node scope){
        for(Node n=parent.getFirstChild();n!=null;n=n.getNextSibling()){
            if(!(n instanceof Element e))continue;
            if(is(e,"p"))continue; // a text box has its own paragraph identity
            if(is(e,"del")||is(e,"moveFrom"))continue;
            if(is(e,"hyperlink")){collect(paragraph,e,result,e);continue;}
            if(word(e)&&Set.of("t","tab","br","cr","noBreakHyphen","softHyphen").contains(e.getLocalName())&&
                e.getParentNode() instanceof Element run&&is(run,"r")&&parentParagraph(e)==paragraph){
                String text=switch(e.getLocalName()){
                    case "tab"->"\t";case "br","cr"->"\n";
                    case "noBreakHyphen"->"\u2011";case "softHyphen"->"\u00ad";default->e.getTextContent();
                };
                result.add(new Token(e,run,text,scope));continue;
            }
            collect(paragraph,e,result,scope);
        }
    }
    public String paragraphText(int index){
        StringBuilder text=new StringBuilder();for(Token token:tokens(paragraphs.get(index)))text.append(token.text());
        return text.toString();
    }
    public boolean paragraphEditable(int index){
        Element p=paragraphs.get(index);
        if(!pkg.editable())return false;
        for(Node a=p.getParentNode();a!=null;a=a.getParentNode())
            if(word(a)&&PROTECTED.contains(a.getLocalName()))return false;
        NodeList nodes=p.getElementsByTagNameNS("*","*");
        for(int i=0;i<nodes.getLength();i++){
            Node n=nodes.item(i);
            if(!word(n)||parentParagraph(n)!=p)continue;
            if(PROTECTED.contains(n.getLocalName()))return false;
            if(is(n,"br")){
                String type=((Element)n).getAttributeNS(n.getNamespaceURI(),"type");
                if(!type.isEmpty()&&!type.equals("textWrapping"))return false; // section/page/column breaks
            }
        }
        return true;
    }
    public void replaceParagraphText(int index,String replacement){
        Element paragraph=paragraphs.get(index);
        String next=replacement==null?"":replacement;
        if(next.indexOf('\r')>=0)throw new IllegalArgumentException("Use native line breaks rather than carriage returns");
        if(!next.codePoints().allMatch(DocxSession::xmlCharacter))
            throw new IllegalArgumentException("Text contains unsupported XML characters");
        List<Token> tokens=tokens(paragraph);
        String old=paragraphText(index);
        if(old.equals(next))return;
        if(!paragraphEditable(index))throw new IllegalArgumentException("This paragraph contains protected Word structures");
        if(tokens.isEmpty()){
            Element run=element(paragraph,"r");paragraph.appendChild(run);
            appendText(run,null,next,null);changed=true;return;
        }
        int[] before=old.codePoints().toArray(),after=next.codePoints().toArray();
        int[] owner=new int[before.length];int cursor=0;
        StringBuilder[] values=new StringBuilder[tokens.size()];
        for(int i=0;i<tokens.size();i++){
            values[i]=new StringBuilder();
            int size=tokens.get(i).text().codePointCount(0,tokens.get(i).text().length());
            Arrays.fill(owner,cursor,cursor+size,i);cursor+=size;
        }
        ArrayList<int[]> matches=matches(before,after);
        int a=0,b=0;
        for(int[] match:matches){
            distribute(tokens,owner,values,before,after,a,match[0],b,match[1]);
            values[owner[match[0]]].appendCodePoint(after[match[1]]);
            a=match[0]+1;b=match[1]+1;
        }
        distribute(tokens,owner,values,before,after,a,before.length,b,after.length);
        for(int i=0;i<tokens.size();i++){
            String value=values[i].toString();
            if(!tokens.get(i).text().equals(value))writeToken(tokens.get(i),value);
        }
        if(!paragraphText(index).equals(next))throw new IllegalStateException("Word text readback differs");
        changed=true;
    }
    private static boolean xmlCharacter(int c){
        return c==9||c==10||(c>=32&&c<=0xd7ff)||(c>=0xe000&&c<=0xfffd)||(c>=0x10000&&c<=0x10ffff);
    }
    /** Align unchanged code points first. Small disjoint edits retain the
     * formatting of their unchanged interior runs, not just prefix/suffix. */
    private static ArrayList<int[]> matches(int[] a,int[] b){
        ArrayList<int[]> out=new ArrayList<>();
        int prefix=0,ae=a.length,be=b.length;
        while(prefix<ae&&prefix<be&&a[prefix]==b[prefix]){out.add(new int[]{prefix,prefix});prefix++;}
        while(ae>prefix&&be>prefix&&a[ae-1]==b[be-1]){ae--;be--;}
        int n=ae-prefix,m=be-prefix;
        if(n>0&&m>0&&(long)(n+1)*(m+1)<=ALIGNMENT_BUDGET){
            int stride=m+1;int[] table=new int[(n+1)*stride];
            for(int i=n-1;i>=0;i--)for(int j=m-1;j>=0;j--)
                table[i*stride+j]=a[prefix+i]==b[prefix+j]?1+table[(i+1)*stride+j+1]:
                    Math.max(table[(i+1)*stride+j],table[i*stride+j+1]);
            for(int i=0,j=0;i<n&&j<m;){
                if(a[prefix+i]==b[prefix+j]){out.add(new int[]{prefix+i,prefix+j});i++;j++;}
                else if(table[(i+1)*stride+j]>=table[i*stride+j+1])i++;else j++;
            }
        }
        for(int i=0;i<a.length-ae;i++)out.add(new int[]{ae+i,be+i});
        return out;
    }
    private static void distribute(List<Token> tokens,int[] owner,StringBuilder[] values,int[] old,int[] next,
                                   int from,int to,int start,int end){
        if(start==end)return;
        if(from==to){
            int chosen=owner.length==0?0:from>0?owner[from-1]:owner[0];
            // At a hyperlink boundary, ordinary insertion belongs outside
            // the link unless the insertion is wholly inside that hyperlink.
            if(from>0&&from<owner.length&&tokens.get(owner[from-1]).scope()!=tokens.get(owner[from]).scope()){
                Node left=tokens.get(owner[from-1]).scope(),right=tokens.get(owner[from]).scope();
                if(is(left,"hyperlink")&&!is(right,"hyperlink"))chosen=owner[from];
            }
            for(int i=start;i<end;i++)values[chosen].appendCodePoint(next[i]);
            return;
        }
        // Keep replacement text distributed over the edited formatting runs.
        // Unchanged characters retain exactly their prior run and link scope.
        int length=to-from,newLength=end-start;
        for(int i=0;i<newLength;i++){
            int oldAt=from+(int)((long)i*length/newLength);
            values[owner[oldAt]].appendCodePoint(next[start+i]);
        }
    }
    private Element element(Element context,String local){
        String prefix=context.getPrefix();
        return document.createElementNS(context.getNamespaceURI(),prefix==null?local:prefix+":"+local);
    }
    private void writeToken(Token token,String text){
        Element node=token.node();
        if(is(node,"t")&&text.indexOf('\n')<0&&text.indexOf('\t')<0){
            node.setTextContent(text);
            if(needsSpace(text))node.setAttributeNS(XML,"xml:space","preserve");
            return;
        }
        appendText(token.run(),node,text,is(node,"t")?node:null);
        token.run().removeChild(node);
    }
    private void appendText(Element run,Node before,String value,Element attributes){
        StringBuilder segment=new StringBuilder();
        for(int i=0;i<=value.length();i++){
            char c=i==value.length()?0:value.charAt(i);
            if(c==0||c=='\t'||c=='\n'){
                if(segment.length()>0){
                    Element text=attributes==null?element(run,"t"):(Element)attributes.cloneNode(false);
                    text.setTextContent(segment.toString());
                    if(needsSpace(segment.toString()))text.setAttributeNS(XML,"xml:space","preserve");
                    run.insertBefore(text,before);segment.setLength(0);
                }
                if(c!=0)run.insertBefore(element(run,c=='\t'?"tab":"br"),before);
            }else segment.append(c);
        }
    }
    private static boolean needsSpace(String value){
        return !value.isEmpty()&&(Character.isWhitespace(value.charAt(0))||Character.isWhitespace(value.charAt(value.length()-1)));
    }
    public byte[] serialize()throws Exception{
        if(changed)pkg.entries.put("word/document.xml",XmlUtil.bytes(document));
        return pkg.write();
    }
}
