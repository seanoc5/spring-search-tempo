-- Issue #192: per-file chunk aggregation (stale document-embedding query) looks up embedded
-- chunks by concept_id; without this index each lookup scans content_chunks.
CREATE INDEX IF NOT EXISTS content_chunks_concept_embedded_idx
    ON content_chunks (concept_id)
    WHERE embedding IS NOT NULL;
