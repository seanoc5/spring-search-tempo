-- V16: Issue #168 — document-level embedding on fs_file (roadmap Phase 3.5).
--
-- The vector is the L2-normalized mean of the file's non-null chunk embeddings
-- (v1 aggregation; see FileEmbeddingService). Written only via native SQL.
--   embedding_chunk_count : number of chunk embeddings pooled (staleness check)
--   embedding_source_at   : max(content_chunks.embedding_generated_at) at pooling time
-- A file is stale when either differs from the live chunk aggregate.
-- Idempotent; the HNSW index mirrors docs/sql/essential-postgres-features.sql.

CREATE EXTENSION IF NOT EXISTS vector;

ALTER TABLE fs_file
    ADD COLUMN IF NOT EXISTS embedding vector(1024),
    ADD COLUMN IF NOT EXISTS embedding_generated_at timestamptz,
    ADD COLUMN IF NOT EXISTS embedding_model varchar(255),
    ADD COLUMN IF NOT EXISTS embedding_chunk_count integer,
    ADD COLUMN IF NOT EXISTS embedding_source_at timestamptz;

CREATE INDEX IF NOT EXISTS fs_file_embedding_hnsw_idx
    ON fs_file
    USING hnsw (embedding vector_cosine_ops)
    WITH (m = 16, ef_construction = 64)
    WHERE embedding IS NOT NULL;
