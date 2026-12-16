# CLAUDE.md

Concise guidance for Claude Code when working with Spring Search Tempo.

Domain context: see [docs/architecture/CONTEXT.md](docs/architecture/CONTEXT.md).

Shared UI rules: follow the `oconeco-web-ui` skill. Its source, the decided cross-app UI policy and this app's colours and theme status live in the `oconeco-ui` repo (https://github.com/seanoc5/oconeco-ui), and ship with the skill as `~/.claude/skills/oconeco-web-ui/reference/*.md` (readable inside swarm containers). App-specific rules in this file win on this repo's own syntax gotchas.

---

## Project Overview

**Spring Search Tempo** is a **Spotlight-style full-system search engine** - like macOS Spotlight or Windows Search, but open and extensible. The goal is to index **all real content** across files, emails, bookmarks, and more.

**Design Philosophy**:
- Index **everything readable** on the system (not just user docs)
- **Initial crawl** is heavy (hours for full system) - that's expected
- **Incremental updates** are fast (only changed files)
- Multi-source: files, email, browser, calendar (planned)

**Processing Strategy**:
| Level | What | Examples |
|-------|------|----------|
| SKIP | Exclude entirely | `/proc`, `/sys`, caches, `node_modules`, `.git` |
| LOCATE | Metadata only | Images, videos, audio, archives, binaries |
| INDEX | Full text + metadata | Documents, code, configs, logs, emails |
| ANALYZE | INDEX + NLP | Key docs needing entity extraction, sentiment |

**Tech Stack**: Spring Boot 3.5.7, Kotlin 1.9.25, PostgreSQL 18, Apache Tika 2.9.1, Spring Batch, Spring Modulith

---

## Current Status

**Active Phase**: Phase 2 - NLP Integration (90% complete)

**Phase 1 Complete** (100%):
- File system crawling with pattern-based processing levels
- Apache Tika text extraction (400+ formats)
- PostgreSQL full-text search with GIN indexes
- Incremental crawl using timestamps (size + lastModified comparison)
- SKIP folder optimization (children not enumerated)
- **Overlapping crawl detection** - skip subtrees recently crawled by other configs

**Phase 2 Implemented**:
- Stanford CoreNLP service (NER, POS, sentiment, dependency parsing)
- NLP batch job (`NLPProcessingJobConfiguration`)
- ContentChunk NLP fields (namedEntities, nouns, verbs, sentiment, etc.)
- Email crawling infrastructure (IMAP service, entities, batch jobs)
- Firefox bookmark/history integration
- **NLP auto-trigger after file crawl** (configurable via `app.nlp.auto-trigger`)
- **REST API for manual NLP triggering** (`POST /api/nlp/process`)

**Phase 2 Remaining**:
- Complete email crawl orchestration
- UI enhancements for NLP results display (sentiment badges, entity links)

**Next Phase**: Semantic search with pgvector embeddings

[Full Roadmap →](docs/roadmap.md)

---

## Quick Start

```bash
./gradlew bootRun          # Start app (http://localhost:8085)
./gradlew test             # Run all tests
./gradlew test --tests ModularityTest  # Verify module boundaries
docker compose up -d       # Start PostgreSQL manually if needed
```

[Complete Commands →](docs/reference/commands.md)

---

## Architecture

### Module Structure (Spring Modulith)

```
base/                      # Core domain & business logic
├── service/              # Public API (FSFileService, etc.)
├── model/                # DTOs
├── domain/               # JPA entities (internal)
├── repos/                # Repositories (internal)
└── config/               # Configuration

batch/                     # Spring Batch processing
└── fscrawl/              # File crawling jobs

web/                       # Public web layer
├── controller/           # Web UI
└── rest/                 # REST endpoints
```

**Key Rule**: Modules communicate via **services** and **events**, never direct repository access.

[Module Design Details →](docs/architecture/module-design.md)

### Domain Model (Core Entities)

```kotlin
@Entity
abstract class FSObject {
    @Id @GeneratedValue var id: Long?
    var uri: String
    var lastModified: Instant?
}

@Entity
class FSFile : FSObject() {
    var bodyText: String?           // Extracted text content
    var bodySize: Long?

    // Tika-extracted metadata
    var author: String?
    var title: String?
    var contentType: String?
    var pageCount: Int?
    // ... more metadata fields

    @OneToMany
    var contentChunks: MutableSet<ContentChunks>
}

@Entity
class FSFolder : FSObject() {
    @OneToMany
    var children: MutableSet<FSObject>
}

@Entity
class ContentChunk {
    var chunkType: String?          // "Sentence", "Paragraph"
    var chunkNumber: Int?
    var text: String?

    // NLP annotations (populated by NLPProcessingJob)
    var namedEntities: String?      // JSON: [{text, type, start, end}]
    var tokenAnnotations: String?   // JSON: [{token, tag, lemma}]
    var nouns: String?              // Comma-separated lemmatized nouns
    var verbs: String?              // Comma-separated lemmatized verbs
    var sentiment: String?          // POSITIVE, NEGATIVE, NEUTRAL
    var sentimentScore: Double?     // 0.0 to 1.0
    var nlpProcessedAt: Instant?    // When NLP was run
    var parseTree: String?          // Dependency parse (JSON)

    // FTS (auto-generated by PostgreSQL)
    var ftsVector: ByteArray?       // tsvector GENERATED ALWAYS

    @ManyToOne var concept: FSFile?
    @ManyToOne var emailMessage: EmailMessage?
    @ManyToOne var parentChunk: ContentChunk?
}
```

### Text Extraction

**Service**: `TextExtractionService` (base module)

**Capabilities**:
- Extract text from 400+ formats (PDF, DOCX, XLSX, HTML, etc.)
- Extract metadata (author, title, dates, page count)
- Detect MIME types
- PostgreSQL-safe text sanitization

```kotlin
when (val result = textExtractionService.extractTextAndMetadata(path, maxSize)) {
    is TextAndMetadataResult.Success -> {
        file.bodyText = result.text
        file.author = result.metadata.author
        // ... populate other fields
    }
    is TextAndMetadataResult.Failure -> {
        file.bodyText = "[Extraction failed: ${result.error}]"
    }
}
```

[Text Extraction Details →](docs/architecture/decisions/003-apache-tika.md)

### Processing Levels

Files and folders are processed based on hierarchical pattern matching:

- **SKIP**: Metadata persisted but no further processing
  - Folders: Metadata saved, children NOT enumerated (performance optimization)
  - Files: Metadata saved, NO text extraction
  - Provides audit trail of what was skipped
  - Hidden from UI by default (toggle to show)
- **LOCATE**: Store metadata only (path, size, timestamps)
- **INDEX**: Extract full text + metadata
- **ANALYZE**: INDEX + sentence-level chunking + NLP

**SKIP Optimization**: SKIP folders (like `.git`, `node_modules`) are identified at enumeration time - their contents are never listed from the filesystem, providing significant performance improvement.

Configured via `PatternMatchingService` with folder and file patterns in `application.yml`.

### Overlapping Crawl Detection

Multiple crawl configs can overlap (e.g., `/home/sean/Documents` and `/home/sean/`). The system handles this intelligently:

- **Same config re-runs**: Never skipped (allows aggressive re-crawling)
- **Different config overlap**: If a parent crawl encounters a child config's root that was recently crawled, skip that subtree
- **Freshness threshold**: Configurable per-config (`freshnessHours`, default 24)

```kotlin
// RecentCrawlSkipChecker checks at crawl config roots only
when (val result = recentCrawlChecker.shouldSkipFolder(dir)) {
    is SkipSubtree -> return FileVisitResult.SKIP_SUBTREE  // Another config handled this
    is NotRecentlyCrawled -> // Continue processing
}
```

**Key files**: `RecentCrawlSkipChecker.kt`, `CombinedCrawlReader.kt`, `FsCrawlJobBuilder.kt`

### NLP Processing

**Service**: `NLPService` / `StanfordNLPService` (base module)

**Capabilities**:
- Named Entity Recognition (NER): Person, Organization, Location, Date, Money
- Part-of-Speech (POS) tagging with lemmatization
- Sentiment analysis (sentence and document level)
- Dependency parsing infrastructure

**Triggering**:

1. **Auto-trigger** (default): NLP job runs automatically after successful file crawl
   ```yaml
   app:
     nlp:
       auto-trigger: true  # Set to false to disable
   ```

2. **REST API**: Manual trigger via HTTP
   ```bash
   curl -X POST http://localhost:8085/api/nlp/process
   curl http://localhost:8085/api/nlp/status
   ```

3. **UI**: POST to `/nlp/process` with optional `redirectTo` parameter

**Key Components**:
- `NLPJobLauncher` - Service to launch NLP job programmatically
- `NLPAutoTriggerListener` - JobExecutionListener that triggers NLP after crawl
- `NLPProcessingJobConfiguration` - Spring Batch job definition
- `NLPChunkProcessor` - Processes ContentChunks with Stanford CoreNLP

[NLP Processing Guide →](docs/guides/nlp-processing.md)

---

## Key Patterns

### Module Communication

✅ **Use Events**:
```kotlin
// Publisher
@Service
class FSFileServiceImpl(
    private val publisher: ApplicationEventPublisher
) {
    fun indexFile(id: Long) {
        // Business logic
        publisher.publishEvent(FSFileIndexedEvent(id, uri))
    }
}

// Listener (different module)
@Component
class ChunkingTrigger {
    @EventListener
    fun onFileIndexed(event: FSFileIndexedEvent) {
        triggerChunking(event.fileId)
    }
}
```

✅ **Use Services**:
```kotlin
class MyComponent(
    private val fileService: FSFileService  // ✅ Service interface
)
```

❌ **Don't Access Repos Directly**:
```kotlin
class MyComponent(
    private val fileRepository: FSFileRepository  // ❌ Breaks modularity
)
```

### Adding Entities

1. Create entity extending `FSObject` or standalone
2. Add repository (JpaRepository)
3. Create DTO + MapStruct mapper
4. Create service interface + implementation
5. Optionally add REST resource or controller

[Complete Guide →](docs/guides/adding-entities.md)

### Creating Batch Jobs

1. Create Job configuration with JobBuilder
2. Define Step(s) with chunk size, reader, processor, writer
3. Register job name in application.yml if auto-start

[Complete Guide →](docs/guides/batch-jobs.md)

---

## Common Tasks

| Task | Quick Reference | Full Guide |
|------|----------------|------------|
| Add entity | Entity → Repo → DTO → Mapper → Service | [Guide](docs/guides/adding-entities.md) |
| Add batch job | Config → Steps → Reader/Processor/Writer | [Guide](docs/guides/batch-jobs.md) |
| Add smart-diff format | Implement `SmartDiffStrategy`, declare content-types | [Guide](docs/guides/smart-diff.md) |
| Custom validation | Annotation → Validator → Apply to DTO | [Guide](docs/guides/validation.md) |
| Run specific test | `./gradlew test --tests TestName` | [Commands](docs/reference/commands.md) |
| Verify modules | `./gradlew test --tests ModularityTest` | [Module Design](docs/architecture/module-design.md) |
| Troubleshoot | Check logs, database, container status | [Troubleshooting](docs/reference/troubleshooting.md) |

---

## Configuration

### Database (PostgreSQL)

**Dev credentials** (minti9 bare-metal):
```bash
# CLI access
PGPASSWORD=password psql -h minti9 -p 5432 -U tempo -d tempo

# Connection details
Host: minti9 (or localhost for docker)
Port: 5432
Database: tempo
Username: tempo
Password: password
```

**Schema Management**: Uses JPA `ddl-auto: update` for rapid development. Entity changes automatically update the database schema on startup.

```yaml
spring:
  datasource:
    url: jdbc:postgresql://minti9:5432/tempo
    username: tempo
    password: password
  jpa:
    hibernate:
      ddl-auto: update  # Handles schema changes automatically
```

### Database Reset (Fresh Start)

For a clean slate, use the reset script:

```bash
# Full reset with seed data (recommended for fresh installs)
./docs/sql/reset-database.sh --seed

# Reset without seed data
./docs/sql/reset-database.sh

# Manual steps (if script doesn't work):
PGPASSWORD=password psql -h minti9 -U postgres -c "DROP DATABASE tempo; CREATE DATABASE tempo OWNER tempo;"
./gradlew bootRun                    # JPA creates schema
PGPASSWORD=password psql -h minti9 -U tempo -d tempo -f docs/sql/essential-postgres-features.sql
```

**What JPA handles**: All tables, columns, relationships, indexes on FKs

**What requires manual SQL** (`essential-postgres-features.sql`):
- pgvector extension + HNSW indexes
- FTS GENERATED columns + GIN indexes
- Custom search functions (`search_full_text`, `search_chunks_with_sentiment`)
- Materialized views (`search_stats`)
- CHECK constraints for enums

**Restoring a backup** (`scripts/db/restore.sh`): a dump already contains the schema, FTS columns, indexes and Flyway history. Do NOT run `reset-database.sh` or `essential-postgres-features.sql` afterwards; run `scripts/db/verify-restore.sh`. [Backup/Restore Guide →](docs/reference/backup-restore.md)

**Legacy migrations**: Archived in `docs/sql/archive/` for reference. Tag `pre-sql-consolidation` marks the last state using incremental migrations.

### Batch Jobs

```yaml
spring:
  batch:
    job:
      enabled: true               # Run on startup
      name: fsCrawlJob           # Specific job to run
```

**Disable**: Set `enabled: false`

### Security

Default credentials: `user` / `password` (basic auth)

**Configure**: See `SecurityConfig.kt` and `application.yml`

---

## Anti-Patterns

❌ **Don't**:
- Access repositories across module boundaries (use services)
- Expose entities in REST APIs (use DTOs)
- Use `ddl-auto: create-drop` in production
- Ignore transaction boundaries for lazy loading
- Commit files with secrets (.env, credentials.json)
- Add PostgreSQL-specific features (FTS, pgvector) to entities without updating `essential-postgres-features.sql`

✅ **Do**:
- Use event-driven communication between modules
- Work with DTOs at service boundaries
- Add `@Transactional` for lazy loading or use JOIN FETCH
- Run `essential-postgres-features.sql` after schema changes affecting FTS/vectors
- Review staged changes before committing

## Reserved Names (Collision Guardrails)

Avoid framework-reserved names in templates, model attributes, and local vars.

- Thymeleaf web context reserved names:
  - `session`, `param`, `request`, `response`, `application`, `servletContext`
- Do not use these as:
  - `th:each` loop vars, `th:with` vars, fragment args, or `model.addAttribute(...)` keys.
- Spring MVC + Thymeleaf implication:
  - `model.addAttribute("session", ...)` can break template rendering with reserved-word errors.
- Typical failure:
  - `Cannot set variable called 'session' into web variables map: such name is a reserved word`
- Template access:
  - Do not use `#request`, `#session`, `#response`, or other web-context expression objects in templates.
  - Pass required request state through controller/model attributes instead.
- Kotlin naming:
  - Avoid Kotlin keywords (`class`, `object`, `when`, `is`, etc.) for DTO/entity field names unless absolutely required.
  - If unavoidable, Kotlin requires backticks, but this increases binding/template risk.
- HTMX + Thymeleaf naming:
  - Prefer `th:hx-*` processors.
  - In `th:attr`, do not use `hx-on::...`; use `hx-on--...` key form instead.
- Quick scan before committing template/controller changes:
  - `rg -n 'th:each=\"(session|param|request|response|application|servletContext)\\s*:|th:with=\"(session|param|request|response|application|servletContext)\\s*=|addAttribute\\(\"(session|param|request|response|application|servletContext)\"' src/main`

## Thymeleaf + HTMX + SpEL Guardrails

- HTMX response shape:
  - Return fragments for non-boosted HTMX requests.
  - Return full templates or redirects for normal requests and `HX-Boosted` requests.
- HTMX swap targets:
  - If an element uses `hx-target` + `hx-swap="outerHTML"`, the returned fragment root must render the same stable target id/selector.
  - Do not return a `th:block` root when the client expects to swap a concrete container element.
- Event handlers:
  - Never use `th:on*` attributes with string expressions.
  - Use `data-*` attributes plus delegated JavaScript handlers instead.
- SpEL request params:
  - `param.*` values are arrays, not booleans.
  - Use explicit null checks like `${param.expired != null || param.sessionExpired != null}`.
- Template logic:
  - Keep filtering, joins, grouping, and inheritance calculations in controller/service code, not in templates.

---

## Testing

```bash
./gradlew test                          # All tests
./gradlew test --tests ModularityTest   # Module verification
./gradlew cleanTest test                # Force re-run
./gradlew test jacocoTestReport         # With coverage
```

**Testcontainers**: PostgreSQL containers reused between runs for speed. Stop manually if schema changes: `docker stop $(docker ps -q --filter ancestor=postgres:18.0)`

[Testing Guide →](docs/guides/testing.md)

---

## Troubleshooting Quick Fixes

| Issue | Quick Fix |
|-------|-----------|
| Port 8085 in use | `lsof -i :8085` → `kill -9 <PID>` |
| Can't connect DB | `docker compose up -d` |
| Job already complete | Clear batch tables or add timestamp parameter |
| Kapt errors | `./gradlew cleanKapt && rm -rf build/generated/source/kapt` |
| Test containers won't stop | `docker stop $(docker ps -q --filter ancestor=postgres:18.0)` |
| LazyInitializationException | Add `@Transactional` or use JOIN FETCH |
| FTS/search broken after reset | Run `essential-postgres-features.sql` |
| Schema out of sync | `./docs/sql/reset-database.sh --seed` |

[Complete Troubleshooting →](docs/reference/troubleshooting.md)

---

## Technology Decisions

- **Kotlin**: Null safety, concise syntax, great Spring support ([ADR-001](docs/architecture/decisions/001-use-kotlin.md))
- **Spring Modulith**: Enforced boundaries, migration path to microservices ([ADR-002](docs/architecture/decisions/002-spring-modulith.md))
- **Apache Tika**: 400+ formats, unified API, production-ready ([ADR-003](docs/architecture/decisions/003-apache-tika.md))
- **PostgreSQL**: Full-text search, JSONB, pgvector ready
- **Testcontainers**: Real DB in tests, matches production

---

## Documentation

- **Guides**: [docs/guides/](docs/guides/) - Step-by-step tutorials
- **Architecture**: [docs/architecture/](docs/architecture/) - Design decisions and module structure
- **Reference**: [docs/reference/](docs/reference/) - Commands, config, troubleshooting
- **README**: [README.md](README.md) - Human-facing project overview

---

**Last Updated**: 2026-03-14
**Version**: 0.2.1
**Project Lead**: Sean
