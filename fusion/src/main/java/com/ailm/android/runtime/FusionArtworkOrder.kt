package com.ailm.android.runtime

/** Shared evidence for the library page, its filters and its count.
 * A missing column cannot win a sort or turn into a made-up zero.
 * Never compose the width from one observation and height from another. */
internal object FusionArtworkOrder {
    const val modified="(CASE WHEN i.modified_at_ms>0 THEN i.modified_at_ms WHEN i.last_modified_ms>0 THEN i.last_modified_ms END)"
    private const val observed="(CASE WHEN i.modified_at_ms>0 THEN i.modified_at_ms WHEN i.last_modified_ms>0 THEN i.last_modified_ms ELSE 0 END)"
    /** Same freshness rule as dimensions, with a mandatory exact extent for
     * operations that actually bind a digest. SQL aliases: f → fingerprint,
     * i → image. Legacy null clocks never outrank a newer scan. */
    const val currentFingerprint="""length(f.sha256)=64 AND f.source_size_bytes>0 AND f.source_size_bytes=i.size_bytes
        AND (f.source_modified_ms=$observed OR (f.source_modified_ms IS NULL AND f.updated_at_ms>=i.scanned_at_ms))"""
    /** A personalized rating is not original-based merely because it has
     * numbers. Require completed, reviewed analysis and a digest bound to
     * the same current bytes. In rating queries s is the automation state. */
    const val reviewedOriginal="""CASE WHEN ($currentFingerprint) AND f.sha256 NOT GLOB '*[^a-f0-9]*'
        AND s.source_modified_at_ms=COALESCE(i.modified_at_ms,i.last_modified_ms,0)
        AND s.pipeline_complete=1 AND s.needs_review=0
        AND s.state IN ('complete','waiting_for_knowledge') THEN 1 ELSE 0 END"""
    const val join=" LEFT JOIN fusion_image_fingerprints dimensions ON dimensions.image_id=i.image_id "+
        "AND length(dimensions.sha256)=64 AND dimensions.source_size_bytes>0 "+
        "AND (i.size_bytes IS NULL OR i.size_bytes<=0 OR dimensions.source_size_bytes=i.size_bytes) "+
        "AND (dimensions.source_modified_ms=$observed OR (dimensions.source_modified_ms IS NULL "+
        "AND dimensions.updated_at_ms>=i.scanned_at_ms))"
    const val size="(CASE WHEN i.size_bytes>0 THEN i.size_bytes ELSE dimensions.source_size_bytes END)"
    private const val stored="i.width BETWEEN 1 AND 2147483647 AND i.height BETWEEN 1 AND 2147483647"
    private const val decoded="dimensions.pixel_width BETWEEN 1 AND 2147483647 AND dimensions.pixel_height BETWEEN 1 AND 2147483647"
    const val width="(CASE WHEN $stored THEN i.width WHEN $decoded THEN dimensions.pixel_width END)"
    const val height="(CASE WHEN $stored THEN i.height WHEN $decoded THEN dimensions.pixel_height END)"
    const val orientation="(CASE WHEN $width>$height THEN 'landscape' WHEN $height>$width THEN 'portrait' WHEN $width=$height THEN 'square' END)"
    private const val area="(CASE WHEN $stored THEN i.width*i.height WHEN $decoded THEN dimensions.pixel_width*dimensions.pixel_height END)"
    private const val folder="NULLIF(trim(i.folder_name),'') COLLATE NOCASE"

    /** SQLite RANDOM() per page skipped and duplicated images. Integer
     * arithmetic here stays inside signed 64 bits. The two odd products
     * and folded high bits permute positive 31-bit IDs; the final image ID
     * tie breaker in searchImages also orders any imported outliers. */
    private fun shuffled(seed:Int):String{
        val salt=seed.toLong() and 2147483647L
        val mix="((((i.image_id+$salt)&2147483647)*1103515245+12345)&2147483647)"
        // XOR without a SQLite extension: (a OR b) - (a AND b).
        return "(((($mix|($mix>>16))-($mix&($mix>>16)))*48271)&2147483647) ASC"
    }

    fun clause(options:LibraryQueryOptions):String {
        if(options.semanticAfterId!=null)return "i.image_id ASC"
        val dir=if(options.sortDirection.equals("asc",true))"ASC" else "DESC"
        fun known(value:String)=if(dir=="ASC")"($value IS NULL) ASC, $value ASC" else "$value DESC"
        return when(options.sortBy.lowercase()){
            "filename","filename_asc","filename_desc" -> {
                val order=when(options.sortBy.lowercase()){
                    "filename_asc"->"ASC"
                    "filename_desc"->"DESC"
                    else->dir
                }
                "i.filename COLLATE NOCASE $order"
            }
            "date","date_modified"->known(modified)
            "source"->known(folder)+", i.folder_uri $dir"
            "date_captured"->known("dimensions.captured_local")
            "size"->known(size)
            "resolution"->known(area)
            "date_added","import_order"->known("i.imported_order")
            "random"->shuffled(options.shuffleSeed)
            else->"i.imported_order DESC"
        }
    }
}
