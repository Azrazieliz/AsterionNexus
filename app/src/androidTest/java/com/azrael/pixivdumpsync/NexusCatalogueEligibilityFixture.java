package com.azrael.pixivdumpsync;

import com.ailm.android.runtime.AutomationImageCandidate;
import com.ailm.android.runtime.FusionResolutionStore;
import com.ailm.android.runtime.LocalDatabase;
import java.util.ArrayList;
import java.util.List;

/** Exercise the real internal Kotlin count/keyset implementation without
 * exposing a production testing API or replacing Android SQLite. */
final class NexusCatalogueEligibilityFixture {
    static void verify(LocalDatabase database) {
        FusionResolutionStore store = new FusionResolutionStore(database);
        for (int mode = 0; mode < 3; mode++) {
            boolean force = mode == 1, failed = mode == 2;
            List<AutomationImageCandidate> found = new ArrayList<>();
            long order = -1;
            int id = 0;
            int total = store.countAutomationImages(force, failed, null, null);
            while (true) {
                List<AutomationImageCandidate> page = store.automationImageBatch(force, order, id, 11, failed);
                if (page.isEmpty()) break;
                found.addAll(page);
                AutomationImageCandidate last = page.get(page.size() - 1);
                if (!(last.getImportedOrder() > order || last.getImageId() > id))
                    throw new AssertionError("Eligibility cursor did not advance");
                order = last.getImportedOrder();
                id = last.getImageId();
                int remaining = store.countAutomationImages(force, failed, order, id);
                if (remaining != total - found.size())
                    throw new AssertionError("Post-cursor count differs from paged eligibility in mode " + mode);
                if (found.size() > 700) throw new AssertionError("Eligibility paging did not terminate");
            }
            if (found.size() != total) throw new AssertionError("Count and selected rows disagree in mode " + mode);
        }
    }
}
