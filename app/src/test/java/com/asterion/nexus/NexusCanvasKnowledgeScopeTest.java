package com.asterion.nexus;

import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class NexusCanvasKnowledgeScopeTest {
    @Test public void editUsesRegionalRootsWithoutDestroyingExactGenerationSelections(){
        var selected=List.of("K01","K02","K03","K04");
        assertEquals(List.of("K02","K04"),selected.stream()
            .filter(role->NexusCanvasKnowledgeScope.applies(role,true)).toList());
        assertEquals(selected,selected.stream()
            .filter(role->NexusCanvasKnowledgeScope.applies(role,false)).toList());
        assertFalse(NexusCanvasKnowledgeScope.applies("K06",false));
        assertFalse(NexusCanvasKnowledgeScope.applies("K07",true));
    }

    @Test public void independentKnowledgeDisclosureDoesNotChangeTheAdvancedList(){
        assertFalse(NexusCanvasKnowledgeScope.showChoices(true,false));
        assertTrue(NexusCanvasKnowledgeScope.showChoices(true,true));
        assertTrue(NexusCanvasKnowledgeScope.showChoices(false,false));
        assertTrue(NexusCanvasKnowledgeScope.showChoices(false,true));
    }
}
