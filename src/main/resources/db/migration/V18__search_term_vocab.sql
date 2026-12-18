-- V18: Issue #209 — vocabulary of embedded terms for opt-in search query expansion.
--
-- One row per single-word lemmatized noun harvested from content_chunks.nouns, with its
-- embedding (same model/dimension as chunk embeddings). At query time the query is embedded and
-- the nearest terms are OR'd into the tsquery. Written by QueryExpansionService.refreshVocabulary
-- (batch step of embeddingProcessingJob); additive, idempotent, safe to re-run.

CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE IF NOT EXISTS search_term_vocab (
    term                    varchar(64) PRIMARY KEY,
    doc_freq                integer     NOT NULL DEFAULT 0,
    embedding               vector(1024),
    embedding_model         varchar(100),
    embedding_generated_at  timestamptz
);

CREATE INDEX IF NOT EXISTS search_term_vocab_embedding_hnsw_idx
    ON search_term_vocab
    USING hnsw (embedding vector_cosine_ops)
    WITH (m = 16, ef_construction = 64)
    WHERE embedding IS NOT NULL;
