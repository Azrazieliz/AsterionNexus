package com.asterion.nexus;

/** Incremental PDF-specific projection migration. Never delete existing
 * searchable rows before replacement, rebind an indistinguishable SHA copy,
 * or repeatedly restart a current complete/partial evidence revision. */
final class NexusPdfIndexPolicy {
    static final String METHOD="pdf_native_rendered_v1";
    static final String UPGRADE="""
        UPDATE books SET state='queued',next_chapter=0,error=NULL,updated=?
        WHERE sha=? AND source_location=? AND lower(mime)='application/pdf' AND state IN ('complete','partial')
        AND EXISTS(SELECT 1 FROM chapters c WHERE c.sha=books.sha
          AND c.source_method IN ('native_text','native_ocr'))
        """;
    // Called at the existing OCR capability recovery boundary. Resume at
    // the first still-unreconciled page, preserving prior verified pages.
    // An observed but disagreeing/partial OCR model does not restart every
    // application launch. Retry it through the existing explicit revision
    // path; this startup recovery only resumes unavailable model evidence.
    static final String RETRY_UNRECONCILED="""
        UPDATE books SET state='queued',error=NULL,updated=?,next_chapter=(
          SELECT min(c.chapter) FROM chapters c WHERE c.sha=books.sha
            AND c.source_method='pdf_native_rendered_v1'
            AND c.coverage='native_text_unreconciled_visual' AND coalesce(c.model_id,'')='' AND coalesce(c.model_version,'')='')
        WHERE lower(mime)='application/pdf' AND state='partial' AND source_location IS NOT NULL
          AND EXISTS(SELECT 1 FROM chapters c WHERE c.sha=books.sha
            AND c.source_method='pdf_native_rendered_v1'
            AND c.coverage='native_text_unreconciled_visual' AND coalesce(c.model_id,'')='' AND coalesce(c.model_version,'')='')
        """;
    private NexusPdfIndexPolicy(){}
}
