package com.asterion.nexus;

import java.io.*;
import java.net.URI;
import java.util.*;
import java.util.zip.*;

/** A bounded, in-memory 3D archive. No extraction to disk or external/network resolution. */
final class NexusGltfBundle {
    static String safePath(String name)throws IOException{
        if(name.isEmpty()||name.length()>65535||name.startsWith("/")||name.indexOf('\\')>=0||name.indexOf(':')>=0||name.chars().anyMatch(Character::isISOControl))
            throw new IOException("Unsafe model resource path");
        for(String part:name.split("/",-1))if(part.isEmpty()||part.equals(".")||part.equals(".."))throw new IOException("Unsafe model resource path");
        return name;
    }
    /** Resolve dependencies inside this package, including sibling texture
     * directories. Parent references cannot escape the archive root and
     * never become host filesystem or network paths. */
    static String resolveResource(String model,String uri)throws IOException{
        try{
            URI reference=new URI(uri);
            if(reference.isAbsolute()||reference.getAuthority()!=null||reference.getQuery()!=null||reference.getFragment()!=null||
                reference.getPath()==null||reference.getPath().isEmpty()||reference.getPath().startsWith("/"))
                throw new IOException("Only relative packaged model resources are allowed");
            String path=reference.getPath();
            if(path.indexOf('\\')>=0||path.indexOf(':')>=0||path.chars().anyMatch(Character::isISOControl))
                throw new IOException("Unsafe model resource path");
            Deque<String> parts=new ArrayDeque<>();
            String parent=model.substring(0,model.lastIndexOf('/')+1);
            for(String part:(parent+path).split("/",-1)){
                if(part.isEmpty())throw new IOException("Empty model resource component");
                if(part.equals("."))continue;
                if(part.equals("..")){
                    if(parts.isEmpty())throw new IOException("Model resource escapes package");
                    parts.removeLast();
                }else parts.addLast(part);
            }
            return safePath(String.join("/",parts));
        }catch(java.net.URISyntaxException ex){throw new IOException("Invalid packaged resource URI",ex);}
    }
    static byte[] model(byte[] input,NexusGltfEmbedded.Resource resources,byte[] motion)throws IOException{
        if(NexusMmdPreview.recognizes(input))return NexusMmdPreview.asGlb(input,resources,motion);
        if(motion!=null)throw new IOException("VMD motion can only be applied to an MMD model");
        if(NexusObjGltf.recognizes(input))return NexusObjGltf.asGlb(input,resources);
        return NexusGltfEmbedded.asGlb(input,resources);
    }
    static byte[] normalize(byte[] input)throws IOException{return normalize(input,null);}
    static byte[] normalize(byte[] input,NexusGltfEmbedded.Resource sibling)throws IOException{return normalize(input,null,sibling);}
    static byte[] normalize(byte[] input,byte[] motion,NexusGltfEmbedded.Resource sibling)throws IOException{
        if(input.length<4)throw new IOException("Model size invalid");
        if(input[0]!='P'||input[1]!='K'||input[2]!=3||input[3]!=4){
            // The self-contained and linked glTF paths use live workspace
            // in their own decoder. MMD conversion remains separately bounded.
            if(motion!=null&&NexusGltfWorkspace.conversionLimit()<=0)throw new IOException("MMD model and motion workspace unavailable");
            return model(input,sibling,motion);
        }
        // Streaming-only sources cannot use selected-entry random access.
        // This legacy compatibility route retains bounded expanded members
        // and admits against current capacity, not a fixed archive extent.
        final long limit=NexusGltfWorkspace.conversionLimit();
        if(limit<=(motion==null?0:motion.length))throw new IOException("Packaged model conversion workspace unavailable");
        // Packaged dependencies never fall back to the surrounding folder:
        // the archive's own manifest and root are the complete authority.
        Map<String,byte[]> files=new HashMap<>();
        long total=motion==null?0:motion.length,metadata=0;String model=null;
        try(ZipInputStream zip=new ZipInputStream(new ByteArrayInputStream(input))){
            for(ZipEntry entry;(entry=zip.getNextEntry())!=null;){
                String raw=entry.getName();
                metadata=Math.addExact(metadata,512L+2L*raw.length());
                if(metadata>limit-total)throw new IOException("Model archive directory workspace exceeded");
                if(entry.isDirectory()){safePath(raw.endsWith("/")?raw.substring(0,raw.length()-1):raw);if(zip.read()!=-1)throw new IOException("Nonempty directory entry");continue;}
                String name=safePath(raw);
                if(files.containsKey(name))throw new IOException("Duplicate model archive entry");
                ByteArrayOutputStream out=new ByteArrayOutputStream();
                byte[] buffer=new byte[32768];
                for(int n;(n=zip.read(buffer))!=-1;){
                    if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Cancelled");
                    if(n==0)throw new IOException("Incomplete packaged resource read");
                    total=Math.addExact(total,n);
                    if(total>limit-metadata)throw new IOException("Expanded model archive workspace exceeded");
                    out.write(buffer,0,n);
                }
                files.put(name,out.toByteArray());
                String lower=name.toLowerCase(Locale.ROOT);
                if(lower.endsWith(".gltf")||lower.endsWith(".glb")||lower.endsWith(".pmx")||lower.endsWith(".pmd")||lower.endsWith(".obj")){
                    if(model!=null)throw new IOException("Package must contain exactly one model");
                    model=name;
                }
            }
        }
        if(model==null)throw new IOException("No supported model in package");
        final String selected=model;
        return model(files.get(selected),uri->{
            String name=resolveResource(selected,uri);
            byte[] bytes=files.get(name);
            if(bytes==null)throw new IOException("Missing packaged model resource: "+name);
            return bytes;
        },motion);
    }
}
