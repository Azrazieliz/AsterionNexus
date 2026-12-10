
package com.asterion.nexus;

import java.util.*;

/** Fail-closed exact repeated-edge planner. A digest covers both tracks, packet
 * flags, lengths and timestamps relative to a video random-access boundary.
 * It does not infer a recap, OP or ED from visual similarity alone.
 */
final class NexusRepeatedEdges {
    static final long MIN=8_000_000L,MAX=180_000_000L;
    static final class Span {
        final long start,end;
        final String digest;
        Span(long start,long end,String digest){this.start=start;this.end=end;this.digest=digest;}
        long length(){return end-start;}
        boolean same(Span other){return digest!=null&&other.digest!=null&&
            length()>0&&length()==other.length()&&digest.equals(other.digest);}
    }
    static final class Episode {
        final long duration;
        final List<Span> spans;
        Episode(long duration,List<Span> spans){this.duration=duration;this.spans=spans;}
    }
    static final class Cut {
        final long start,end;
        Cut(long start,long end){this.start=start;this.end=end;}
    }
    /** Explicit removal and retained-copy intervals, in source microseconds.
     * The downstream decoded planner must protect these exact witnesses. */
    static final class Removal {
        final int source,witness;
        final Cut removed,retained;
        Removal(int source,Cut removed,int witness,Cut retained){
            if(source==witness||removed.end-removed.start!=retained.end-retained.start)
                throw new IllegalArgumentException("Invalid exact repeat proof");
            this.source=source;this.removed=removed;this.witness=witness;this.retained=retained;
        }
    }
    static final class Plan {
        final List<List<Cut>> kept;
        final List<Removal> removals;
        Plan(List<List<Cut>> kept,List<Removal> removals){
            this.kept=kept;this.removals=removals;
        }
    }
    static List<Cut> plan(List<Episode> episodes){
        return basePlan(episodes,new ArrayList<>(),new ArrayList<>());
    }
    private static List<Cut> basePlan(List<Episode> episodes,List<List<Cut>> protectedSpans,List<Removal> removals){
        List<Cut> result=new ArrayList<>();
        long prefix=0,suffix=0;
        if(episodes.size()>=3){
            long limit=MAX;
            for(Episode ep:episodes)limit=Math.min(limit,ep.duration/4);
            Episode first=episodes.get(0);
            for(int i=0;i<first.spans.size();i++){
                Span candidate=first.spans.get(i);
                if(candidate.start!=prefix||candidate.end>limit||candidate.digest==null)break;
                boolean match=true;
                for(Episode ep:episodes){
                    if(i>=ep.spans.size()||ep.spans.get(i).start!=prefix||
                        !candidate.same(ep.spans.get(i))){match=false;break;}
                }
                if(!match)break;
                prefix=candidate.end;
            }
            if(prefix<MIN)prefix=0;
            for(int i=1;i<=first.spans.size();i++){
                Span candidate=first.spans.get(first.spans.size()-i);
                long remaining=first.duration-candidate.start;
                if(candidate.end!=first.duration-suffix||remaining>limit||candidate.digest==null)break;
                boolean match=true;
                for(Episode ep:episodes){
                    if(i>ep.spans.size()){match=false;break;}
                    Span other=ep.spans.get(ep.spans.size()-i);
                    if(other.end!=ep.duration-suffix||!candidate.same(other)){match=false;break;}
                }
                if(!match)break;
                suffix=remaining;
            }
            if(suffix<MIN)suffix=0;
        }
        for(int i=0;i<episodes.size();i++){
            Episode ep=episodes.get(i);
            long start=i==0?0:prefix,end=i==episodes.size()-1?ep.duration:ep.duration-suffix;
            if(start<0||end>ep.duration||end<=start||end-start<ep.duration/2)
                result.add(new Cut(0,ep.duration));
            else result.add(new Cut(start,end));
        }
        // Adjacent duplicate footage is removable only when exact A/V packet
        // evidence proves the same continuous material survives in another episode.
        // Never consume a witness used to justify another cut.
        for(Episode ep:episodes)protectedSpans.add(new ArrayList<>());
        if(!episodes.isEmpty()){
            // Retain the common first opening and final ending as witnesses.
            if(prefix>0){
                Cut proof=new Cut(0,prefix);protectedSpans.get(0).add(proof);
                for(int i=1;i<episodes.size();i++)if(result.get(i).start==prefix)
                    removals.add(new Removal(i,new Cut(0,prefix),0,proof));
            }
            if(suffix>0){
                int last=episodes.size()-1;
                Cut proof=new Cut(episodes.get(last).duration-suffix,episodes.get(last).duration);
                protectedSpans.get(last).add(proof);
                for(int i=0;i<last;i++)if(result.get(i).end==episodes.get(i).duration-suffix)
                    removals.add(new Removal(i,new Cut(result.get(i).end,episodes.get(i).duration),last,proof));
            }
        }
        for(int i=1;i<episodes.size();i++)
            extend(episodes,result,protectedSpans,removals,i,i-1,true);
        for(int i=episodes.size()-2;i>=0;i--)
            extend(episodes,result,protectedSpans,removals,i,i+1,false);
        return result;
    }
    private static boolean overlaps(Cut a,Cut b){return a.start<b.end&&b.start<a.end;}
    private static final class CommonRun {
        final List<Cut> occurrences;
        final long length;
        CommonRun(List<Cut> occurrences,long length){this.occurrences=occurrences;this.length=length;}
    }
    private static String key(Span s){return s.digest+":"+s.length();}
    private static boolean eligible(Span s,Cut kept,Episode ep,boolean early){
        long limit=Math.min(MAX,ep.duration/4);
        return s.digest!=null&&s.length()>0&&s.start>=kept.start&&s.end<=kept.end&&
            (early?s.end<=limit:s.start>=ep.duration-limit);
    }
    /** Find one unambiguous, continuous, exact repeated sequence in the
     * bounded early/late window of every selected episode. Unlike the
     * prefix/suffix planner, the copies may occur at different offsets.
     * Each constituent packet digest/length must occur exactly once in
     * each respective retained edge. Repeated static or ambiguous tokens
     * break the run. There is no inferred semantic score. */
    private static CommonRun commonRun(List<Episode> episodes,List<Cut> kept,boolean early){
        if(episodes.size()<3)return null;
        ArrayList<Map<String,Integer>> positions=new ArrayList<>();
        for(int i=0;i<episodes.size();i++){
            Episode ep=episodes.get(i);Map<String,Integer> index=new HashMap<>();
            for(int j=0;j<ep.spans.size();j++){
                Span s=ep.spans.get(j);
                if(eligible(s,kept.get(i),ep,early)){
                    String k=key(s);
                    index.put(k,index.containsKey(k)?-1:j);
                }
            }
            positions.add(index);
        }
        Episode first=episodes.get(0);
        int n=episodes.size();
        int[] previous=new int[n],start=new int[n];
        Arrays.fill(previous,-1);
        int count=0;long length=0;
        CommonRun best=null;
        boolean tied=false;
        for(int j=0;j<first.spans.size();j++){
            Span candidate=first.spans.get(j);
            int[] current=new int[n];
            boolean match=eligible(candidate,kept.get(0),first,early);
            if(match)for(int i=0;i<n;i++){
                current[i]=positions.get(i).getOrDefault(key(candidate),-1);
                if(current[i]<0||!candidate.same(episodes.get(i).spans.get(current[i]))){match=false;break;}
            }
            if(!match){count=0;length=0;Arrays.fill(previous,-1);continue;}
            boolean contiguous=count>0;
            if(contiguous)for(int i=0;i<n;i++){
                List<Span> spans=episodes.get(i).spans;
                if(current[i]!=previous[i]+1||spans.get(previous[i]).end!=spans.get(current[i]).start){
                    contiguous=false;break;
                }
            }
            if(!contiguous){count=0;length=0;start=current.clone();}
            count++;length+=candidate.length();previous=current;
            // Unique positions exclude repeated identical span tokens. Two
            // different consecutive exact spans are required for new cuts.
            if(count<2||length<MIN||length>MAX)continue;
            if(best!=null&&length<best.length)continue;
            ArrayList<Cut> copies=new ArrayList<>();
            for(int i=0;i<n;i++){
                List<Span> spans=episodes.get(i).spans;
                copies.add(new Cut(spans.get(start[i]).start,spans.get(current[i]).end));
            }
            if(best!=null&&length==best.length){
                boolean same=true;
                for(int i=0;i<n;i++)if(best.occurrences.get(i).start!=copies.get(i).start||
                    best.occurrences.get(i).end!=copies.get(i).end){same=false;break;}
                if(!same)tied=true;
            }else{best=new CommonRun(copies,length);tied=false;}
        }
        return tied?null:best;
    }
    private static List<Cut> subtract(List<Cut> input,Cut removal){
        ArrayList<Cut> out=new ArrayList<>();
        for(Cut kept:input){
            if(!overlaps(kept,removal)){out.add(kept);continue;}
            if(kept.start<removal.start)out.add(new Cut(kept.start,removal.start));
            if(removal.end<kept.end)out.add(new Cut(removal.end,kept.end));
        }
        return out;
    }
    private static long retainedLength(List<Cut> ranges){
        long total=0;for(Cut range:ranges)total+=range.end-range.start;return total;
    }
    /** Up to three retained intervals per episode. Preserve the previous
     * exact edge cuts and their witnesses, then remove a repeated internal
     * early/late sequence only if the entire group has a surviving copy.
     * A unique cold open or post-credit scene remains in the timeline. */
    static List<List<Cut>> timelines(List<Episode> episodes){
        return planWithWitnesses(episodes).kept;
    }
    static Plan planWithWitnesses(List<Episode> episodes){
        List<List<Cut>> protections=new ArrayList<>();
        List<Removal> removals=new ArrayList<>();
        List<Cut> base=basePlan(episodes,protections,removals);
        List<List<Cut>> kept=new ArrayList<>();
        for(Cut range:base)kept.add(new ArrayList<>(Collections.singletonList(range)));
        for(boolean early:new boolean[]{true,false}){
            CommonRun run=commonRun(episodes,base,early);
            if(run==null)continue;
            int witness=early?0:episodes.size()-1;
            Cut proof=run.occurrences.get(witness);
            if(kept.get(witness).stream().noneMatch(r->r.start<=proof.start&&r.end>=proof.end))continue;
            ArrayList<List<Cut>> proposed=new ArrayList<>(kept);
            boolean valid=true;
            for(int i=0;i<episodes.size();i++){
                if(i==witness)continue;
                Cut remove=run.occurrences.get(i);
                if(protections.get(i).stream().anyMatch(p->overlaps(p,remove))||
                    kept.get(i).stream().noneMatch(r->r.start<=remove.start&&r.end>=remove.end)){
                    valid=false;break;
                }
                List<Cut> next=subtract(kept.get(i),remove);
                if(next.isEmpty()||next.size()>3||retainedLength(next)<episodes.get(i).duration/2){
                    valid=false;break;
                }
                proposed.set(i,next);
            }
            if(valid){
                kept=proposed;protections.get(witness).add(proof);
                for(int i=0;i<episodes.size();i++)if(i!=witness)
                    removals.add(new Removal(i,run.occurrences.get(i),witness,proof));
            }
        }
        // Verify the exact complement and every surviving witness before
        // exposing any cut to either remux or decoded composition.
        for(int i=0;i<episodes.size();i++){
            final int source=i;
            List<Cut> expected=new ArrayList<>(Collections.singletonList(new Cut(0,episodes.get(i).duration)));
            for(Removal r:removals)if(r.source==source)expected=subtract(expected,r.removed);
            List<Cut> actual=kept.get(i);
            if(expected.size()!=actual.size())throw new IllegalStateException("Exact cut complement changed");
            for(int j=0;j<actual.size();j++)if(expected.get(j).start!=actual.get(j).start||
                expected.get(j).end!=actual.get(j).end)throw new IllegalStateException("Exact cut complement changed");
        }
        for(Removal r:removals)if(kept.get(r.witness).stream().noneMatch(k->
            k.start<=r.retained.start&&k.end>=r.retained.end))
            throw new IllegalStateException("Exact repeat witness lost");
        return new Plan(kept,removals);
    }
    private static void extend(List<Episode> episodes,List<Cut> kept,List<List<Cut>> protectedSpans,
                               List<Removal> removals,int targetIndex,int witnessIndex,boolean early){
        Episode target=episodes.get(targetIndex), witness=episodes.get(witnessIndex);
        Cut current=kept.get(targetIndex), surviving=kept.get(witnessIndex);
        long limit=Math.min(MAX,target.duration/4);
        if(limit<MIN||target.spans.isEmpty()||witness.spans.isEmpty())return;
        // Bound comparisons to edge spans only (full-length un-hashed spans cannot match).
        ArrayList<Span> edge=new ArrayList<>();
        for(Span s:target.spans){
            if(s.start>=current.start&&s.end<=current.end&&s.digest!=null&&
                (early?s.end<=limit:s.start>=target.duration-limit))edge.add(s);
        }
        if(!early)Collections.reverse(edge);
        if(edge.isEmpty()||(early?edge.get(0).start!=current.start:edge.get(0).end!=current.end))return;
        ArrayList<Span> proof=new ArrayList<>();
        long witnessLimit=Math.min(MAX,witness.duration/4);
        for(Span s:witness.spans)
            if(s.digest!=null&&s.start>=surviving.start&&s.end<=surviving.end&&
                // An immediate end-to-start repetition cannot distinguish a
                // preview from a recap. Preserve both unless the other copy
                // lies inside the opposite edge rather than at its boundary.
                (early?s.start>=witness.duration-witnessLimit&&s.end<witness.duration:
                    s.end<=witnessLimit&&s.start>0))proof.add(s);
        if(!early)Collections.reverse(proof);
        Cut best=null, bestProof=null;
        long bestLength=0;boolean ambiguous=false;
        for(int j=0;j<proof.size();j++){
            long length=0;
            for(int k=0;k<edge.size()&&j+k<proof.size();k++){
                Span a=edge.get(k),q=proof.get(j+k);
                if(!a.same(q))break;
                if(k>0){
                    Span pa=edge.get(k-1),pq=proof.get(j+k-1);
                    if(early?(pa.end!=a.start||pq.end!=q.start):(a.end!=pa.start||q.end!=pq.start))break;
                }
                length+=a.length();
                if(length<MIN||length<bestLength)continue;
                Cut candidate=early?new Cut(current.start,a.end):new Cut(a.start,current.end);
                Cut keptAfter=early?new Cut(candidate.end,current.end):new Cut(current.start,candidate.start);
                if(keptAfter.end-keptAfter.start<target.duration/2)break;
                if(protectedSpans.get(targetIndex).stream().anyMatch(x->overlaps(x,candidate)))break;
                Span first=proof.get(j);
                Cut candidateProof=new Cut(Math.min(first.start,q.start),Math.max(first.end,q.end));
                if(length==bestLength){
                    if(bestProof!=null&&(bestProof.start!=candidateProof.start||bestProof.end!=candidateProof.end))
                        ambiguous=true;
                }else{best=candidate;bestProof=candidateProof;bestLength=length;ambiguous=false;}
            }
        }
        if(best!=null&&!ambiguous){
            kept.set(targetIndex,early?new Cut(best.end,current.end):new Cut(current.start,best.start));
            protectedSpans.get(witnessIndex).add(bestProof);
            removals.add(new Removal(targetIndex,best,witnessIndex,bestProof));
        }
    }
}
