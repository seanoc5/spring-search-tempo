# Semantic Search: Document-Level (File) Embeddings

Chunk-level semantic search (`/api/search/semantic`) is described in the roadmap (Phase 3). This note covers the
file-level layer added in issue #168 (roadmap Phase 3.5).

## What is stored

`fs_file.embedding vector(1024)` (same model/dimension as chunks: Ollama `mxbai-embed-large`) plus bookkeeping columns
`embedding_generated_at`, `embedding_model`, `embedding_chunk_count`, `embedding_source_at`. Added by Flyway `V16`;
the partial HNSW index `fs_file_embedding_hnsw_idx` (cosine, `WHERE embedding IS NOT NULL`) is in both `V16` and
`docs/sql/essential-postgres-features.sql`.

The entity maps the column read-as-NULL on purpose: Hibernate cannot hydrate a non-null pgvector into a `FloatArray`.
All reads/writes are native SQL (`FSFileRepository`).

## Aggregation (v1)

**L2-normalized mean pooling** over the file's non-null chunk embeddings: pgvector `avg(embedding)`, then scaled to
unit length in `EmbeddingAggregation.l2Normalize`. All chunks weigh equally. To try length-weighting, max-pooling or
reranking variants, replace `FileEmbeddingServiceImpl.aggregateFile`; staleness tracking and search are unaffected.

## When it runs

`embeddingProcessingJob` has a second step, `fileEmbeddingAggregationStep`, after the chunk step. It is idempotent:
a file is recomputed only when it has no document embedding, its count of embedded chunks changed, or a chunk was
(re-)embedded after the last pooling (`embedding_source_at`). Files whose chunks lost all embeddings get their
document embedding cleared. Email documents are out of scope.

## REST

| Endpoint | Meaning |
|---|---|
| `GET /api/search/semantic/files?q=&limit=&maxDistance=` | embed the query, K-NN over file vectors |
| `GET /api/search/semantic/similar-files/{id}?limit=` | files nearest to a file; `[]` if it has no document embedding yet |

Both return `[{fileId, label, uri, title, contentType, distance, similarity}]` ordered by ascending cosine distance.
