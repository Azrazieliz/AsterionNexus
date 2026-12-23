package org.asterion.runtime;

import android.test.AndroidTestCase;
import java.util.UUID;
import org.json.JSONObject;

/** Grant and retained-pointer checks for the native population launcher. */
public final class NativeResearchPopulationNavigationTest extends AndroidTestCase {
    public void testPopulationPointerIsSeparateAndScoped()throws Exception{
        String scope=ResearchRunPointers.scope(UUID.randomUUID().toString(),"1111111111111111111111111111111111111111111111111111111111111111");
        String other=ResearchRunPointers.scope(UUID.randomUUID().toString(),"2222222222222222222222222222222222222222222222222222222222222222");
        String population="research-population-"+UUID.randomUUID();
        ResearchRunPointers pointers=new ResearchRunPointers(getContext());
        pointers.rememberPopulation(scope,population);
        assertEquals(population,pointers.recentPopulation(scope).get(0));
        assertTrue(pointers.recentPopulation(other).isEmpty());assertTrue(pointers.recent(scope).isEmpty());
        assertFalse(ResearchRunPointers.validRun(population));assertFalse(ResearchRunPointers.validPopulation("../"+population));
    }
    public void testExactReportRejectsOtherRevisionRunAndMissingGrant()throws Exception{
        String run="research-population-17";
        JSONObject scope=new JSONObject().put("available",true).put("populationResearch",true).put("namespace","creator").put("revision","one");
        JSONObject report=new JSONObject().put("protocol","asterion.native-research-population/1").put("run",run)
            .put("producer","creator").put("producerRevision","one").put("phase","active").put("sequence",1);
        assertTrue(NativeResearchPopulationPane.exactReport(report,scope,run));
        assertFalse(NativeResearchPopulationPane.exactReport(report,scope,"research-population-18"));
        report.put("producerRevision","other");assertFalse(NativeResearchPopulationPane.exactReport(report,scope,run));
        report.put("producerRevision","one");scope.put("populationResearch",false);
        assertFalse(NativeResearchPopulationPane.exactReport(report,scope,run));
    }
}
