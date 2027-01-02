package com.asterion.nexus;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.parser.Parser;
import org.jsoup.select.NodeTraversor;
import org.jsoup.select.NodeVisitor;

/** A language-discovery witness for all literal readable XHTML slots,
 * independent of body-search postings. One code point per observed script;
 * neither markup paths nor excluded executable/annotation text are evidence. */
final class NexusEpubReadingScripts {
    private NexusEpubReadingScripts(){}
    static String dom(String markup,AtomicBoolean stop)throws IOException {
        if(markup.toUpperCase(java.util.Locale.ROOT).contains("<!ENTITY"))
            throw new IOException("EPUB contains unsupported entity declarations");
        NexusCjkTerms.Scripts scripts=new NexusCjkTerms.Scripts();
        int[] excluded={0};
        NodeTraversor.traverse(new NodeVisitor(){
            public void head(Node node,int depth){
                if(stop.get()||Thread.currentThread().isInterrupted())throw new java.util.concurrent.CancellationException();
                if(node instanceof Element element){
                    if(NexusEpubReadableAttributes.INSTANCE.excludedElement(element.nodeName()))excluded[0]++;
                    if(excluded[0]==0)for(org.jsoup.nodes.Attribute attr:element.attributes())
                        if(NexusEpubReadableAttributes.INSTANCE.readable(element,attr.getKey()))scripts.add(attr.getValue());
                }else if(excluded[0]==0&&node instanceof TextNode text)scripts.add(text.getWholeText());
            }
            public void tail(Node node,int depth){
                if(node instanceof Element&&NexusEpubReadableAttributes.INSTANCE.excludedElement(node.nodeName()))excluded[0]--;
            }
        },Jsoup.parse(markup,"",Parser.xmlParser()));
        if(stop.get()||Thread.currentThread().isInterrupted())throw new InterruptedIOException("EPUB language witness interrupted");
        return scripts.text();
    }
    /** Feed the exact same events as the existing unbounded body stream. */
    static final class Stream {
        private final NexusCjkTerms.Scripts scripts=new NexusCjkTerms.Scripts();
        private int excluded=0;
        private final String kind;
        private final java.util.ArrayDeque<String> stack=new java.util.ArrayDeque<>();
        Stream(){this("xhtml");}
        Stream(String kind){if(!java.util.Set.of("xhtml","opf","ncx").contains(kind))throw new IllegalArgumentException("Reading metadata kind");this.kind=kind;}
        private boolean readableText(){
            String owner=stack.peek();
            return switch(kind){
                case "opf" -> java.util.Set.of("title","description","subject").contains(owner==null?"":owner);
                case "ncx" -> "text".equals(owner)&&(stack.contains("navlabel")||stack.contains("doctitle"));
                default -> true;
            };
        }
        void declaration(String text)throws IOException {
            if(text!=null&&(text.contains("[")||text.toUpperCase(java.util.Locale.ROOT).contains("ENTITY")))
                throw new IOException("EPUB contains unsupported entity declarations");
        }
        boolean start(String name){
            stack.push(name.substring(name.lastIndexOf(':')+1).toLowerCase(java.util.Locale.ROOT));
            if(NexusEpubReadableAttributes.INSTANCE.excludedElement(name))excluded++;
            return excluded==0;
        }
        void attribute(String name,String namespace,String key,String value,String type,String meta){
            if(excluded==0&&NexusEpubReadableAttributes.INSTANCE.readable(name,namespace==null?"":namespace,key,type==null?"":type,meta==null?"":meta))
                scripts.add(value);
        }
        void end(String name)throws IOException {
            if(stack.isEmpty()||!stack.pop().equals(name.substring(name.lastIndexOf(':')+1).toLowerCase(java.util.Locale.ROOT)))throw new IOException("Incomplete reading metadata structure");
            if(NexusEpubReadableAttributes.INSTANCE.excludedElement(name))excluded--;
        }
        void text(String value)throws IOException {
            if(excluded==0&&readableText()){if(value==null)throw new IOException("Unresolved EPUB text entity");scripts.add(value);}
        }
        String finish()throws IOException {
            if(excluded!=0||!stack.isEmpty())throw new IOException("Incomplete EPUB literal coverage");
            return scripts.text();
        }
    }
}
