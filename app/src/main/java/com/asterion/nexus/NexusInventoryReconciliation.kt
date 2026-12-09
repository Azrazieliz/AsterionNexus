package com.asterion.nexus

import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject

/** Reconcile the exact retained source observations, not guessed filename,
 * provider MD5, automation-candidate counts or physical-location aliases.
 * Called in a single journal read transaction. No original bytes are read. */
internal object NexusInventoryReconciliation {
    fun summarize(db:SQLiteDatabase,ids:List<String>):JSONObject{
        val dimensions=JSONObject()
        val names=listOf("modality","availability","integrity","provenance","acquisitionEligibility")
        for(name in names)dimensions.put(name,JSONObject())
        var locations=0L
        var knownLocations=0L
        var knownHashes=0L
        var crossSourceHashes=0L
        var verifiedLocations=0L
        var verifiedHashes=0L
        if(ids.isNotEmpty()){
            require(ids.distinct().size==ids.size&&ids.size<=64)
            val marks=ids.joinToString(","){"?"}
            val args=ids.toTypedArray()
            val observed="""SELECT e.inventory_id,e.ordinal,
                CASE WHEN v.state='READY' THEN v.sha
                     WHEN v.state='FAILED' THEN NULL
                     WHEN f.availability IN ('source-changed','no-retained-readable-backing') THEN NULL
                     ELSE f.sha END AS known_sha,
                CASE WHEN v.state='READY' THEN v.sha ELSE NULL END AS verified_sha,
                COALESCE(f.modality,'unassessed') AS modality,
                COALESCE(f.availability,'unassessed') AS availability,
                CASE WHEN v.state='READY' THEN 'verified-this-inventory'
                     WHEN v.state='FAILED' THEN 'verification-failed'
                     WHEN v.state='REVALIDATION_REQUIRED' THEN 'historical-revalidation-required'
                     ELSE COALESCE(f.integrity,'unassessed') END AS integrity,
                COALESCE(f.provenance,'unassessed') AS provenance,
                COALESCE(f.eligibility,'unassessed') AS eligibility
                FROM inventory_entries e
                LEFT JOIN inventory_facts f ON f.inventory_id=e.inventory_id AND f.ordinal=e.ordinal
                LEFT JOIN verification v ON v.inventory_id=e.inventory_id AND v.ordinal=e.ordinal
                WHERE e.inventory_id IN ($marks)"""
            db.rawQuery("""SELECT COUNT(*),COUNT(known_sha),COUNT(DISTINCT known_sha),
                COUNT(verified_sha),COUNT(DISTINCT verified_sha) FROM ($observed)""",args).use{
                check(it.moveToFirst())
                locations=it.getLong(0);knownLocations=it.getLong(1);knownHashes=it.getLong(2)
                verifiedLocations=it.getLong(3);verifiedHashes=it.getLong(4)
            }
            db.rawQuery("""SELECT COUNT(*) FROM (
                SELECT known_sha FROM ($observed) WHERE known_sha IS NOT NULL
                GROUP BY known_sha HAVING COUNT(DISTINCT inventory_id)>1)""",args).use{
                check(it.moveToFirst());crossSourceHashes=it.getLong(0)
            }
            db.rawQuery("""SELECT modality,availability,integrity,provenance,eligibility,COUNT(*)
                FROM ($observed) GROUP BY modality,availability,integrity,provenance,eligibility""",args).use{rows->
                while(rows.moveToNext()){
                    val count=rows.getLong(5)
                    for((column,name) in names.withIndex()){
                        val bucket=dimensions.getJSONObject(name)
                        val key=rows.getString(column)
                        bucket.put(key,Math.addExact(bucket.optLong(key),count))
                    }
                }
            }
        }
        return JSONObject().put("observedSourceLocations",locations)
            .put("locationsWithKnownContentHash",knownLocations)
            .put("distinctKnownContentHashes",knownHashes)
            .put("knownDuplicateHashLocations",knownLocations-knownHashes)
            .put("knownHashesPresentInMultipleSources",crossSourceHashes)
            .put("locationsWithUnresolvedContentHash",locations-knownLocations)
            .put("verifiedLocationsInSelectedInventories",verifiedLocations)
            .put("distinctVerifiedContentHashes",verifiedHashes)
            .put("dimensions",dimensions)
            .put("countUnit","retained-source-locations-not-distinct-physical-paths")
            .put("hashBasis","exact-verified-or-retained-SHA256; failed and unavailable retained locations excluded")
            .put("wholeLibraryUniqueCountKnown",false)
    }
}
