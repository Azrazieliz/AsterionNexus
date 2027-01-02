package com.asterion.nexus

/** Acquisition comparison units must match: a complete work's source transfer
 * expense is not the size of one Gallery image or a translated publication.
 * These read-only queries bind measured originals to the current active roster
 * and a verified publication under this account. No cost is an owner rating. */
internal object NexusDownloadCostEvidence {
    const val VERIFIED_WORKS="""SELECT w.id FROM works w JOIN members m ON m.work_id=w.id
        JOIN bindings b ON b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version
        JOIN objects o ON o.id=b.object_id
        WHERE w.module=? AND o.account=? AND w.inventory=1 AND w.removed=0
        AND m.active=1 AND m.removed=0 AND b.verified_at>0 AND o.verified_at>0 AND o.valid=1
        GROUP BY w.id ORDER BY MAX(b.verified_at) DESC,w.id LIMIT 128"""
    // EXISTS, not JOIN, avoids counting alternate publication receipts twice.
    // The complete active roster is required: removed, stale, unbound and
    // unknown source costs exclude the work from the measured baseline.
    const val VERIFIED_WORK_BYTES="""SELECT CASE WHEN COUNT(*)>0 AND COUNT(source_cost)=COUNT(*)
        THEN SUM(source_cost) ELSE NULL END FROM (
        SELECT CASE WHEN m.removed=0 AND EXISTS(SELECT 1 FROM bindings b JOIN objects o ON o.id=b.object_id
            WHERE b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version
            AND o.account=? AND b.verified_at>0 AND o.verified_at>0 AND o.valid=1)
        THEN COALESCE(CASE WHEN original.bytes>0 THEN original.bytes END,
           CASE WHEN m.bytes>0 AND m.sha IS NOT NULL AND EXISTS(SELECT 1 FROM bindings b JOIN objects o ON o.id=b.object_id
              WHERE b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version AND o.account=?
              AND b.verified_at>0 AND o.verified_at>0 AND o.valid=1 AND o.sha=m.sha AND o.bytes=m.bytes)
           THEN m.bytes END) END AS source_cost
        FROM members m LEFT JOIN observed_originals original
            ON original.work_id=m.work_id AND original.member_id=m.id AND original.version=m.version
        WHERE m.work_id=? AND m.active=1)"""
    // Individual torrent destinations compare individual source costs, not
    // the full package. Actual source observations precede publisher guesses.
    const val VERIFIED_MEMBER_BYTES="""SELECT original.work_id,original.member_id,original.version,original.bytes
        FROM observed_originals original JOIN members m ON m.work_id=original.work_id AND m.id=original.member_id AND m.version=original.version
        JOIN works w ON w.id=m.work_id JOIN bindings b ON b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version
        JOIN objects o ON o.id=b.object_id WHERE COALESCE(m.destination,w.module)=? AND o.account=?
        AND m.active=1 AND m.removed=0 AND original.bytes>0 AND b.verified_at>0 AND o.verified_at>0 AND o.valid=1
        GROUP BY original.work_id,original.member_id,original.version,original.bytes
        ORDER BY MAX(b.verified_at) DESC,original.work_id,original.member_id LIMIT 128"""
    const val DECLARED_MEMBER_BYTES="""SELECT m.bytes FROM members m JOIN works w ON w.id=m.work_id
        JOIN sources s ON s.id=w.source_id AND s.module=w.module WHERE COALESCE(m.destination,w.module)=?
        AND w.inventory=1 AND w.removed=0 AND s.enabled=1 AND m.active=1 AND m.removed=0 AND m.bytes>0
        ORDER BY w.changed DESC,w.id,m.ordinal LIMIT 128"""
}
