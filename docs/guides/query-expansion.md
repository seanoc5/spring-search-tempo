# Query expansion with embeddings (opt-in)

Full-text search misses synonyms: a search for `car` does not find a document that only says
`automobile`. Query expansion fixes that by also searching a few *related terms*, found by
embedding similarity. It is **off by default**; a request opts in with `expand=true`.

## How it works

1. **Vocabulary (batch step).** `search_term_vocab` holds single-word lemmatized nouns taken from
   `content_chunks.nouns` (the NLP output), each with an embedding from the same model as the
   chunks. `searchVocabularyStep`, the last step of `embeddingProcessingJob`, adds nouns that occur in
   at least `min-doc-freq` chunks and are not yet embedded, most frequent first, at most
   `max-new-terms` per run. It is idempotent and stops quietly if the embedding service is down.
   Run the job as usual: `curl -X POST http://localhost:8086/api/embedding/process`. Until it has run once
   after chunks are NLP-processed, the vocabulary is empty and `expand=true` adds nothing.
2. **Expand.** The query is embedded and the `k` nearest vocabulary terms within `max-distance`
   (cosine) are taken, minus words already in the query.
3. **Search.** The tsquery becomes `(original) | t1 | t2 ...`. Ranking is
   `ts_rank(original) + weight * ts_rank(t1 | t2 ...)`, so documents with only expansion terms rank
   below documents with the original terms. Expansion terms are highlighted in snippets.

Queries that use NOT (`!`) are never expanded, so exclusions keep their meaning.

If the embedding service is down, or the vocabulary is empty, the search silently runs without
expansion (the UI says why).

## Using it

| Surface | How |
|---|---|
| Web UI (`/search`) | "Expand query with related terms" toggle; the added terms show as "also searched: ...". |
| REST `GET /api/search` | `?q=car&expand=true[&expandK=8]`. Added terms are in the `X-Search-Expanded-Terms` response header (or the reason in `X-Search-Expansion-Note`). The body is unchanged. |

Only the combined search (`/search`, `/api/search`) expands; `/api/search/files`, `/chunks`,
semantic and hybrid search are unchanged. Bookmarks in `/search` expand too (same tsquery).

## Configuration (`app.search.expansion.*`)

| Key | Default | Meaning |
|---|---|---|
| `k` | 5 | Default number of terms added. |
| `max-k` | 20 | Upper bound for `expandK`. |
| `weight` | 0.3 | Rank weight of expansion terms (original terms = 1.0). |
| `max-distance` | 0.5 | Max cosine distance for a term to qualify. Lower = stricter. Tune against your model. |
| `vocab.min-doc-freq` | 2 | A noun must appear in this many chunks to enter the vocabulary. |
| `vocab.max-new-terms` | 2000 | Terms embedded per batch run (one embedding call each). |

**Changing the embedding model:** vocabulary terms are embedded once and never recomputed, so after
switching `app.embedding.model-name` run `TRUNCATE search_term_vocab;` and re-run the embedding job
(otherwise old and new vectors are mixed and distances are meaningless).

Vocabulary terms are restricted to `[a-z][a-z0-9]+` so they can never change the meaning of the tsquery.

## Latency (fixture corpus)

Measured by `QueryExpansionIT` (`latency with and without expansion on a fixture corpus`): 603 files in
a Testcontainers Postgres, median of 50 runs, **stub embedding service**, 2026-12-17:

| Step | Median |
|---|---|
| Plain search (`car`) | 2.5 ms |
| Search with 2 expansion terms | 2.3 ms |
| Vocabulary nearest-term lookup | 0.4 ms |

So the database side adds well under a millisecond here. **Not measured:** the real embedding call
(Ollama `mxbai-embed-large`) that expansion makes per request; expect it to dominate (tens of
milliseconds on GPU, more on CPU). Check with `curl -w '%{time_total}'` on your own instance, with and
without `expand=true`.
