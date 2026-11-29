package com.asterion.nexus;

/** An isolated, trusted, local-only continuous image document.
 * The DOM is a moving viewport window, never one node per page in a book.
 * Images retain their natural dimensions along the scrolling axis.
 */
final class NexusContinuousLayout {
    private NexusContinuousLayout() {}
    static String html(int count,int current,boolean horizontal) {
        if(count<1||current<0||current>=count)throw new IllegalArgumentException("Invalid reader position");
        return """
            <!doctype html><html><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1, user-scalable=yes">
            <meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src https://fg-assets.invalid; style-src 'unsafe-inline'; script-src 'unsafe-inline'">
            <style>
            html,body{margin:0;padding:0;background:#11141a;color:#e5e7eb;overflow-anchor:none}
            #track{display:flex;flex-direction:column;align-items:center;width:100%}
            section{position:relative;flex:none;width:100%;margin:0;padding:0}
            section.pending{min-height:70vh}
            img{display:block;width:100%;height:auto}
            section.error{min-height:45vh;display:flex;align-items:center;justify-content:center}
            button{background:#24272d;color:#e5e7eb;border:0;border-radius:12px;padding:14px;font:16px sans-serif}
            body.horizontal #track{height:100vh;width:max-content;min-width:100%;flex-direction:row;align-items:center}
            body.horizontal section{height:100%;width:auto}
            body.horizontal section.pending{min-width:65vw;min-height:0}
            body.horizontal section.error{min-width:50vw}
            body.horizontal img{width:auto;height:100%}
            </style></head><body class="__ORIENTATION__"><main id="track"></main>
            <script>
            "use strict";
            const total=__COUNT__, horizontal=__HORIZONTAL__, track=document.getElementById("track");
            let first=0,last=0,anchor=__CURRENT__,busy=false,scheduled=false,epoch=0;
            const pages=new Map(), measured=new Map();
            const axis=horizontal?"left":"top";
            function coordinate(node){return node.getBoundingClientRect()[axis]}
            function extent(node){const r=node.getBoundingClientRect();return horizontal?r.width:r.height}
            function shift(amount){if(amount)window.scrollBy(horizontal?amount:0,horizontal?0:amount)}
            function source(index){return "https://fg-assets.invalid/nexus-page/"+index}
            const observer=new ResizeObserver(entries=>{
                let delta=0;
                for(const entry of entries){
                    const node=entry.target,index=Number(node.dataset.page);
                    if(pages.get(index)!==node)continue;
                    const size=extent(node),previous=measured.get(index);
                    measured.set(index,size);
                    if(previous!==undefined&&index<anchor&&!busy)delta+=size-previous;
                }
                shift(delta);
                schedule();
            });
            function load(node,index,attempt=0){
                node.className="pending";
                const image=document.createElement("img");
                image.alt="Page "+(index+1);
                image.decoding="async";
                image.loading="lazy";
                image.onload=()=>{if(pages.get(index)===node){node.className="";schedule()}};
                image.onerror=()=>{
                    if(pages.get(index)!==node)return;
                    node.className="error";
                    const retry=document.createElement("button");
                    retry.textContent="Retry page "+(index+1);
                    retry.onclick=()=>load(node,index,attempt+1);
                    node.replaceChildren(retry);schedule();
                };
                node.replaceChildren(image);
                image.src=source(index)+(attempt?"?retry="+attempt:"");
            }
            function insert(index,prepend){
                const node=document.createElement("section");
                node.dataset.page=String(index);
                pages.set(index,node);
                if(prepend)track.prepend(node);else track.append(node);
                load(node,index);measured.set(index,extent(node));observer.observe(node);
            }
            function remove(index){
                const node=pages.get(index);
                if(node){observer.unobserve(node);node.remove();pages.delete(index);measured.delete(index)}
            }
            function announce(index){
                if(index<0||index>=total)return;
                anchor=index;document.title="nexus-page:"+index;
            }
            function jump(index){
                if(!Number.isInteger(index)||index<0||index>=total)return;
                busy=true;
                const token=++epoch;
                if(!pages.has(index)){
                    for(const old of Array.from(pages.keys()))remove(old);
                    first=Math.max(0,index-4);last=Math.min(total,index+6);
                    for(let i=first;i<last;i++)insert(i,false);
                }
                announce(index);
                requestAnimationFrame(()=>{
                    if(token!==epoch)return;
                    const node=pages.get(index);
                    if(node)node.scrollIntoView({block:"start",inline:"start",behavior:"instant"});
                    requestAnimationFrame(()=>{if(token===epoch){busy=false;schedule()}});
                });
            }
            function update(){
                scheduled=false;if(busy||!pages.size)return;
                const middle=(horizontal?window.innerWidth:window.innerHeight)/2;
                let best=anchor,distance=Infinity;
                for(const [index,node] of pages){
                    const rect=node.getBoundingClientRect();
                    const start=rect[axis],end=horizontal?rect.right:rect.bottom;
                    const d=middle<start?start-middle:middle>end?middle-end:0;
                    if(d<distance){best=index;distance=d}
                }
                announce(best);
                const node=pages.get(best),before=coordinate(node);
                if(best-first<3&&first>0){
                    const lower=Math.max(0,first-5);
                    while(first>lower)insert(--first,true);
                }
                if(last-best<4&&last<total){
                    const upper=Math.min(total,last+5);
                    while(last<upper)insert(last++,false);
                }
                while(best-first>9)remove(first++);
                while(last-best>11)remove(--last);
                shift(coordinate(node)-before);
            }
            function schedule(){if(!scheduled){scheduled=true;requestAnimationFrame(update)}}
            window.addEventListener("scroll",schedule,{passive:true});
            window.addEventListener("resize",schedule);
            window.nexusJump=jump;
            jump(__CURRENT__);
            </script></body></html>
            """.replace("__COUNT__",Integer.toString(count))
               .replace("__CURRENT__",Integer.toString(current))
               .replace("__HORIZONTAL__",Boolean.toString(horizontal))
               .replace("__ORIENTATION__",horizontal?"horizontal":"vertical");
    }
}
