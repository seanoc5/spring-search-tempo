# Search Performance Baseline

Repeatable latency measurement for the three search endpoints, so roadmap
latency targets ("search < 200ms", "p95 < 500ms") are checked against numbers
instead of assumed. Harness: [`scripts/perf/search-baseline.sh`](../../scripts/perf/search-baseline.sh).

## How to run

```bash
./gradlew bootRun                      # app on :8085, basic auth user/password
# DB defaults come from scripts/db/lib.sh (PGHOST/PGPORT/PGUSER/PGDATABASE/PGPASSWORD)
scripts/perf/search-baseline.sh                       # 10 warm-up + 50 timed per endpoint
scripts/perf/search-baseline.sh --requests 200 --tsv /tmp/baseline.tsv
scripts/perf/search-baseline.sh --queries my-queries.txt --require-semantic
FTS_BUDGET_MS=150 HYBRID_BUDGET_MS=400 scripts/perf/search-baseline.sh
```

| Endpoint | Path | Default p95 budget |
|---|---|---|
| fts | `GET /api/search?q=` | 200 ms |
| semantic | `GET /api/search/semantic?q=` | 500 ms |
| hybrid | `GET /api/search/hybrid?q=` | 500 ms |

Behaviour worth knowing:

- Requests are sequential (one at a time); this is a latency baseline, not a load test.
  Latency is curl `time_total` (includes JSON transfer). Percentiles are nearest-rank.
- Corpus size (`fs_file`, `fs_folder`, `content_chunks`, chunks with an embedding) is queried
  from the DB and printed with every run. If the DB cannot be read the run aborts (exit 2).
- Semantic and hybrid are marked **SKIPPED** (never recorded) when the Ollama embedding service
  is down, no chunk has an embedding, or a warm-up request fails. `--require-semantic` turns a skip into a failure.
- Exit code: 0 = all measured endpoints within budget; 1 = p95 over budget, any non-200 response,
  or a required endpoint skipped; 2 = setup problem (app unreachable, bad auth, no DB stats).
- Cross-check: the app records `tempo.search.duration` (Micrometer, `SearchMetricsAspect`),
  which excludes HTTP/serialization time; expect it to sit below the harness numbers.
- The default query set is small and cycled, so Postgres page cache is warm by the timed phase.
  These are warm-cache numbers; cold-cache latency is not measured.

## Recorded baseline

**Status: not yet recorded.** The worker that built the harness had no running tempo app and no
`tempo` database to measure (port 8085 on the build host answered with a different application,
and `minti9` had no `tempo` database), so recording numbers would have meant inventing them.
The harness itself was exercised against a local stub HTTP server to check percentiles, budget
exit codes, skip-on-Ollama-down and error paths; those stub timings are not a baseline.

To record the first baseline, run the script against a crawled and embedded corpus, then paste
its header block and table below:

```
date / host / cpu / git / corpus / embedding model   <- header of script output
endpoint  status  n  errors  p50_ms  p95_ms  p99_ms  max_ms  budget_p95   <- table
```

| Date | Git | Hardware | Corpus (fs_file / content_chunks / with embedding) | fts p50/p95/p99 | semantic p50/p95/p99 | hybrid p50/p95/p99 |
|---|---|---|---|---|---|---|
| _pending_ | | | | | | |
