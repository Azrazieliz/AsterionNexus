
package com.asterion.nexus;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;
public class NexusRepeatedEdgesTest {
    private static NexusRepeatedEdges.Episode episode(String story,String tail){
        return new NexusRepeatedEdges.Episode(100_000_000L,Arrays.asList(
            new NexusRepeatedEdges.Span(0,10_000_000L,"opening"),
            new NexusRepeatedEdges.Span(10_000_000L,90_000_000L,story),
            new NexusRepeatedEdges.Span(90_000_000L,100_000_000L,tail)));
    }
    @Test public void keepFirstOpeningAndLastEnding(){
        List<NexusRepeatedEdges.Cut> cuts=NexusRepeatedEdges.plan(Arrays.asList(episode("a","ending"),episode("b","ending"),episode("c","ending")));
        assertEquals(0,cuts.get(0).start);
        assertEquals(90_000_000L,cuts.get(0).end);
        assertEquals(10_000_000L,cuts.get(1).start);
        assertEquals(90_000_000L,cuts.get(1).end);
        assertEquals(10_000_000L,cuts.get(2).start);
        assertEquals(100_000_000L,cuts.get(2).end);
    }
    @Test public void uncertainEndingAndTwoEpisodesNotCut(){
        List<NexusRepeatedEdges.Cut> cuts=NexusRepeatedEdges.plan(Arrays.asList(episode("a","ending"),episode("b","different"),episode("c","ending")));
        for(NexusRepeatedEdges.Cut cut:cuts)assertEquals(100_000_000L,cut.end);
        cuts=NexusRepeatedEdges.plan(Arrays.asList(episode("a","ending"),episode("b","ending")));
        for(NexusRepeatedEdges.Cut cut:cuts){assertEquals(0,cut.start);assertEquals(100_000_000L,cut.end);}
    }
    @Test public void failedFingerprintCannotAuthorizeCuts(){
        List<NexusRepeatedEdges.Cut> cuts=NexusRepeatedEdges.plan(Arrays.asList(episode("a","ending"),new NexusRepeatedEdges.Episode(100_000_000L,Collections.emptyList()),episode("c","ending")));
        for(NexusRepeatedEdges.Cut cut:cuts){assertEquals(0,cut.start);assertEquals(100_000_000L,cut.end);}
    }

    private static NexusRepeatedEdges.Episode neighbor(String first,String early,String middle,String late,String last){
        return new NexusRepeatedEdges.Episode(100_000_000L,Arrays.asList(
            new NexusRepeatedEdges.Span(0,10_000_000L,first),
            new NexusRepeatedEdges.Span(10_000_000L,20_000_000L,early),
            new NexusRepeatedEdges.Span(20_000_000L,80_000_000L,middle),
            new NexusRepeatedEdges.Span(80_000_000L,90_000_000L,late),
            new NexusRepeatedEdges.Span(90_000_000L,100_000_000L,last)));
    }
    @Test public void exactAdjacentRecapRetainsPriorWitness(){
        List<NexusRepeatedEdges.Cut> cuts=NexusRepeatedEdges.plan(Arrays.asList(
            neighbor("op1","e1","story1","shared","ed1"),neighbor("shared","e2","story2","l2","ed2")));
        assertEquals(0,cuts.get(0).start);
        assertEquals(100_000_000L,cuts.get(0).end);
        assertEquals(10_000_000L,cuts.get(1).start);
        assertEquals(100_000_000L,cuts.get(1).end);
    }
    @Test public void exactAdjacentPreviewRetainsNextWitness(){
        List<NexusRepeatedEdges.Cut> cuts=NexusRepeatedEdges.plan(Arrays.asList(
            neighbor("op1","e1","story1","l1","nextScene"),neighbor("op2","nextScene","story2","l2","ed2")));
        assertEquals(90_000_000L,cuts.get(0).end);
        assertEquals(100_000_000L,cuts.get(1).end);
    }
    @Test public void ambiguousBoundaryRepetitionPreserved(){
        List<NexusRepeatedEdges.Cut> cuts=NexusRepeatedEdges.plan(Arrays.asList(
            neighbor("op1","e1","story1","l1","shared"),neighbor("shared","e2","story2","l2","ed2")));
        assertEquals(100_000_000L,cuts.get(0).end);
        assertEquals(0,cuts.get(1).start);
    }
    private static NexusRepeatedEdges.Episode internal(String id,long cold,long post){
        // Identical packet sequences at varying edge offsets; the other
        // spans have independent source-specific fingerprints.
        long d=120_000_000L,opEnd=cold+10_000_000L,edEnd=d-post,edStart=edEnd-10_000_000L;
        return new NexusRepeatedEdges.Episode(d,Arrays.asList(
            new NexusRepeatedEdges.Span(0,cold,id+"cold"),
            new NexusRepeatedEdges.Span(cold,cold+5_000_000L,"op-a"),
            new NexusRepeatedEdges.Span(cold+5_000_000L,opEnd,"op-b"),
            new NexusRepeatedEdges.Span(opEnd,edStart,null),
            new NexusRepeatedEdges.Span(edStart,edStart+5_000_000L,"ed-a"),
            new NexusRepeatedEdges.Span(edStart+5_000_000L,edEnd,"ed-b"),
            new NexusRepeatedEdges.Span(edEnd,d,id+"post")));
    }
    @Test public void internalOpeningAndEndingPreserveColdOpenAndPostCredits(){
        List<List<NexusRepeatedEdges.Cut>> kept=NexusRepeatedEdges.timelines(Arrays.asList(
            internal("a",3_000_000L,5_000_000L),internal("b",7_000_000L,4_000_000L),internal("c",9_000_000L,6_000_000L)));
        assertEquals(2,kept.get(0).size());
        assertEquals(3,kept.get(1).size());
        assertEquals(2,kept.get(2).size());
        assertEquals(0,kept.get(1).get(0).start);
        assertEquals(7_000_000L,kept.get(1).get(0).end);
        assertEquals(17_000_000L,kept.get(1).get(1).start);
        assertEquals(106_000_000L,kept.get(1).get(1).end);
        assertEquals(116_000_000L,kept.get(1).get(2).start);
        assertEquals(120_000_000L,kept.get(1).get(2).end);
        assertTrue(kept.get(0).stream().anyMatch(r->r.start<=3_000_000L&&r.end>=13_000_000L));
        assertTrue(kept.get(2).stream().anyMatch(r->r.start<=104_000_000L&&r.end>=114_000_000L));
    }
    @Test public void everyExactOmissionHasAnExplicitSurvivingWitness(){
        NexusRepeatedEdges.Plan plan=NexusRepeatedEdges.planWithWitnesses(Arrays.asList(
            internal("a",3_000_000L,5_000_000L),internal("b",7_000_000L,4_000_000L),internal("c",9_000_000L,6_000_000L)));
        assertEquals(4,plan.removals.size());
        for(NexusRepeatedEdges.Removal r:plan.removals){
            assertEquals(r.removed.end-r.removed.start,r.retained.end-r.retained.start);
            assertTrue(plan.kept.get(r.witness).stream().anyMatch(k->k.start<=r.retained.start&&k.end>=r.retained.end));
            assertFalse(plan.kept.get(r.source).stream().anyMatch(k->k.start<r.removed.end&&r.removed.start<k.end));
        }
    }
    @Test public void adjacentRecapAndPrefixRetainDistinctProofs(){
        NexusRepeatedEdges.Plan plan=NexusRepeatedEdges.planWithWitnesses(Arrays.asList(
            neighbor("op1","e1","story1","shared","ed1"),neighbor("shared","e2","story2","l2","ed2")));
        assertEquals(1,plan.removals.size());
        NexusRepeatedEdges.Removal r=plan.removals.get(0);
        assertEquals(1,r.source);assertEquals(0,r.witness);
        assertEquals(0L,r.removed.start);assertEquals(80_000_000L,r.retained.start);
    }
    @Test public void twoEpisodesOrUnverifiedInteriorDoNotCreateInternalCuts(){
        List<List<NexusRepeatedEdges.Cut>> two=NexusRepeatedEdges.timelines(Arrays.asList(
            internal("a",3_000_000L,5_000_000L),internal("b",7_000_000L,4_000_000L)));
        for(List<NexusRepeatedEdges.Cut> ep:two)assertEquals(1,ep.size());
        List<List<NexusRepeatedEdges.Cut>> uncertain=NexusRepeatedEdges.timelines(Arrays.asList(
            internal("a",3_000_000L,5_000_000L),new NexusRepeatedEdges.Episode(120_000_000L,Collections.emptyList()),
            internal("c",9_000_000L,6_000_000L)));
        for(List<NexusRepeatedEdges.Cut> ep:uncertain)assertEquals(1,ep.size());
    }

    private static NexusRepeatedEdges.Episode variant(String id,String edition){
        NexusRepeatedEdges.Episode e=internal(id,3_000_000L,5_000_000L);
        ArrayList<NexusRepeatedEdges.Span> spans=new ArrayList<>();
        for(NexusRepeatedEdges.Span s:e.spans)spans.add(new NexusRepeatedEdges.Span(
            s.start,s.end,s.digest==null?null:edition+s.digest));
        return new NexusRepeatedEdges.Episode(e.duration,spans);
    }

    @Test public void twoDistinctSeasonVersionsRetainTheirOwnFirstOpeningAndLastEnding(){
        NexusRepeatedEdges.Plan plan=NexusRepeatedEdges.planWithWitnesses(Arrays.asList(
            variant("a","S1"),variant("b","S1"),variant("c","S1"),variant("d","S1"),
            variant("e","S2"),variant("f","S2"),variant("g","S2")));
        assertEquals(10,plan.removals.size());
        for(NexusRepeatedEdges.Removal r:plan.removals){
            boolean first=r.source<4,opening=r.removed.start<30_000_000L;
            assertEquals(first?(opening?0:3):(opening?4:6),r.witness);
            assertTrue(plan.kept.get(r.witness).stream().anyMatch(c->c.start<=r.retained.start&&c.end>=r.retained.end));
        }
        for(List<NexusRepeatedEdges.Cut> kept:plan.kept){
            assertEquals(0,kept.get(0).start);
            assertEquals(120_000_000L,kept.get(kept.size()-1).end);
        }
    }

    @Test public void missingEvidenceDoesNotBridgeAnIsolatedPairOrDisableLaterCompleteGroups(){
        NexusRepeatedEdges.Plan plan=NexusRepeatedEdges.planWithWitnesses(Arrays.asList(
            variant("a","S1"),variant("b","S1"),new NexusRepeatedEdges.Episode(120_000_000L,Collections.emptyList()),
            variant("d","S1"),variant("e","S1"),variant("f","S1")));
        assertEquals(4,plan.removals.size());
        for(NexusRepeatedEdges.Removal r:plan.removals)assertTrue(r.source>=3&&r.witness>=3);
    }

    @Test public void overlappingSeasonVersionsThatDisagreeOnOneEpisodeDoNotProposeAnOpeningCut(){
        List<NexusRepeatedEdges.Episode> sequence=new ArrayList<>();
        for(int i=0;i<5;i++){
            List<NexusRepeatedEdges.Span> spans=new ArrayList<>();
            spans.add(new NexusRepeatedEdges.Span(0,2_000_000L,"cold"+i));
            if(i<=2){
                spans.add(new NexusRepeatedEdges.Span(2_000_000L,7_000_000L,"A1"));
                spans.add(new NexusRepeatedEdges.Span(7_000_000L,12_000_000L,"A2"));
            }
            if(i>=2){
                spans.add(new NexusRepeatedEdges.Span(12_000_000L,17_000_000L,"B1"));
                spans.add(new NexusRepeatedEdges.Span(17_000_000L,22_000_000L,"B2"));
            }
            sequence.add(new NexusRepeatedEdges.Episode(120_000_000L,spans));
        }
        assertTrue(NexusRepeatedEdges.planWithWitnesses(sequence).removals.isEmpty());
    }

    @Test public void uncertainAdjacentFootagePreserved(){
        List<NexusRepeatedEdges.Cut> cuts=NexusRepeatedEdges.plan(Arrays.asList(
            neighbor("op1","e1","story1","l1","a"),neighbor("b","e2","story2","l2","ed2")));
        assertEquals(100_000_000L,cuts.get(0).end);
        assertEquals(0,cuts.get(1).start);
    }
}
