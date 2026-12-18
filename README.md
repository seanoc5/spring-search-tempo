# Spring Search Tempo

A **Spotlight-style full-system search engine** built with Spring Boot 3.5. Index your files, email, browser data, and remote hosts with full-text search, NLP analysis, and centralized crawl policy management.

Domain context and glossary: see [docs/architecture/CONTEXT.md](docs/architecture/CONTEXT.md).

[![Kotlin](https://img.shields.io/badge/Kotlin-1.9.25-blue.svg)](https://kotlinlang.org)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.5.7-green.svg)](https://spring.io/projects/spring-boot)
[![PostgreSQL](https://img.shields.io/badge/PostgreSQL-18-blue.svg)](https://www.postgresql.org)
[![License](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)

> **Etymology**: `tempo` is a portmanteau of `temporal` and `tempus` (Latin for "time"), combined with `template` - reflecting this project's focus on time-aware search and serving as a template for search applications.

## Vision

**Spring Search Tempo** aims to be your personal search engine - like macOS Spotlight or Windows Search, but open, extensible, and under your control. The goal is to index **all real content** on your system:

- **Files**: Documents, code, configs, logs - everything readable
- **Email**: IMAP accounts (Gmail, Outlook, etc.)
- **Browser**: Bookmarks and history (Firefox, Chrome)
- **Future**: Calendar, chat, notes, cloud storage

### Indexing Philosophy

| Level | What Gets Indexed | Examples |
|-------|-------------------|----------|
| **SKIP** | Nothing (virtual/volatile) | `/proc`, `/sys`, `/tmp`, caches, build artifacts |
| **LOCATE** | Metadata only | Images, videos, audio, archives, executables |
| **INDEX** | Full text + metadata | Documents, code, configs, emails, logs |
| **ANALYZE** | INDEX + NLP processing | Key documents needing entity extraction, sentiment |

**Initial crawl** will be heavy (hours for a full system), but **incremental updates** are fast - only processing files that changed since the last crawl.

## Features

- 🗂️ **Full System Crawling**: Index entire filesystems with intelligent processing levels
- 🌐 **Remote Crawling**: Crawl Windows/Linux hosts with a thin CLI and central server-side policy
- 📄 **400+ Formats**: Extract text from PDF, DOCX, XLSX, HTML, code, configs, and more (Apache Tika)
- 📊 **Rich Metadata**: Author, title, dates, page count, POSIX attributes
- 🔍 **Full-Text Search**: PostgreSQL GIN indexes with ranking and highlighting
- 🧠 **NLP Analysis**: Named entities, sentiment, POS tagging (Stanford CoreNLP)
- ✂️ **Smart Chunking**: Sentence-level segmentation for precise search
- 📧 **Email Integration**: IMAP crawling for Gmail, Outlook, etc.
- 🔖 **Browser Integration**: Firefox and Chrome/Chromium bookmarks and history
- ⚡ **Incremental Updates**: Only re-process changed files
- 🔄 **Overlapping Crawl Detection**: Smart skipping when crawl configs overlap
- 🏗️ **Modular Architecture**: Spring Modulith-guided module structure with generated docs
- 🚀 **Batch Processing**: Resilient, resumable Spring Batch jobs

## Quick Start

### Prerequisites

- JDK 21+
- Docker & Docker Compose
- Gradle 8+ (or use included wrapper)

### Running the Application

```bash
# Clone the repository
git clone https://github.com/seanoc5/spring-search-tempo.git
cd spring-search-tempo

# Start PostgreSQL (happens automatically with bootRun)
docker compose up -d

# Run the application
./gradlew bootRun

# Access at http://localhost:8086
# Default credentials: user / password
```

### Running Tests

```bash
# Run all tests
./gradlew test

# Run with coverage
./gradlew test jacocoTestReport

# Run the root Modulith documentation test
./gradlew :test --tests com.oconeco.spring_search_tempo.ModularityTest
```

## Architecture

### Technology Stack

- **Language**: Kotlin 1.9.25
- **Framework**: Spring Boot 3.5.7
- **Database**: PostgreSQL 18
- **Text Extraction**: Apache Tika 2.9.1
- **Batch Processing**: Spring Batch
- **Module Architecture**: Spring Modulith
- **ORM**: JPA with Hibernate
- **DTO Mapping**: MapStruct
- **Testing**: JUnit 5, Testcontainers
- **Web UI**: Thymeleaf + HTMX

### Module Structure

```
src/main/kotlin/com/oconeco/spring_search_tempo/
├── base/           # Core domain (entities, services, repos)
├── batch/          # Batch processing jobs
└── web/            # Web UI and public endpoints
```

**Key Architectural Principles**:
- Modules are organized around `base`, `batch`, and `web`
- Spring Modulith verification and documentation are generated from the live codebase
- Cross-module access is now declared via explicit named interfaces instead of a globally open `base` module
- Some internals are still intentionally exposed for operational and batch workflows; docs in `docs/architecture/` describe those tradeoffs

[Read more about architecture →](docs/architecture/module-design.md)

## How It Works

### Initial Crawl vs Incremental Updates

| Aspect | Initial Crawl | Incremental Updates |
|--------|--------------|---------------------|
| **Scope** | Full system | Changed files only |
| **Duration** | Hours (full system) | Seconds to minutes |
| **Frequency** | Once per system | After each change |
| **Resource Usage** | High (background) | Low |

The system tracks `lastModified` timestamps and file sizes. On subsequent crawls, unchanged files are skipped entirely.

### Processing Levels

Files are processed at different levels based on configurable regex patterns:

| Level | Description | Default Targets |
|-------|-------------|-----------------|
| **SKIP** | Metadata only, no children | `.git/`, `node_modules/`, `/proc/`, caches |
| **LOCATE** | Store path, size, timestamps | Images, videos, audio, archives, binaries |
| **INDEX** | Extract full text + metadata | Documents, code, configs, emails, logs |
| **ANALYZE** | INDEX + NLP chunking | READMEs, important docs, research papers |

### Overlapping Crawl Configs

You can define multiple crawl configurations that overlap:
- `/home/sean/Documents` (specific, ANALYZE level)
- `/home/sean/` (general, INDEX level)

The system automatically detects when a parent crawl encounters a recently-crawled child config root and skips that subtree.

[Configuration guide →](docs/guides/crawl-configuration.md)

## Remote Crawling

Spring Search Tempo also supports a **remote crawler CLI** for crawling Windows or Linux hosts and shipping results back to the server.

- Thin client, smart server: classification and policy stay on the server
- Compatible with scheduled Windows deployments
- Supports onboarding/discovery, dry runs, and task-queue based crawling

Start here:

- [Remote Crawler Guide →](docs/guides/remote-crawler.md)
- [Windows Setup →](docs/guides/remote-crawler-windows-setup.md)
- [TLS / LAN Setup →](docs/guides/remote-crawler-tls-lan-setup.md)

## Development

### Project Structure

```
spring-search-tempo/
├── remote-crawler-cli/    # Standalone remote crawler client
├── src/
│   ├── main/
│   │   ├── kotlin/        # Kotlin source code
│   │   └── resources/     # Config, templates, static files
│   └── test/
│       ├── kotlin/        # Test code
│       └── resources/     # Test fixtures
├── docs/
│   ├── guides/           # Step-by-step tutorials
│   ├── architecture/     # Design docs and ADRs
│   └── reference/        # Commands, config, troubleshooting
├── build.gradle.kts      # Root application build
├── docker-compose.yml    # PostgreSQL setup
├── CLAUDE.md            # AI assistant context
└── README.md            # This file
```

### Development Profile

During development, use the `local` profile. In IntelliJ IDEA, add `-Dspring.profiles.active=local` in the VM options of the Run Configuration. Create your own `application-local.yml` file to override settings for development.

### Common Tasks

**Add a new entity**:
```bash
# See docs/guides/adding-entities.md
1. Create entity extending FSObject
2. Add repository
3. Create DTO + mapper
4. Create service interface + implementation
5. Add REST resource or controller
```

**Create a batch job**:
```bash
# See docs/guides/batch-jobs.md
1. Create job configuration
2. Define reader, processor, writer
3. Register in application.yml
```

**Run specific tests**:
```bash
./gradlew :test --tests "FSFileServiceTest"
./gradlew :test --tests "com.oconeco.spring_search_tempo.ModularityTest"
```

[Complete developer guide →](docs/guides/)

## Configuration

### Database

```yaml
# application.yml
spring:
  datasource:
    url: jdbc:postgresql://localhost:5432/tempo
    username: postgres
    password: postgres
```


### Security

```yaml
spring:
  security:
    user:
      name: user
      password: password
```

**Production**: Use environment variables or external config for credentials.

### Batch Jobs

```yaml
spring:
  batch:
    job:
      enabled: true
      name: fsCrawlJob
```

[Full configuration reference →](docs/reference/configuration.md)

### Windows Packaging (jpackage)

Build a native Windows installer with bundled Java:

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\windows\build-jpackage.ps1 `
  -InstallerType msi `
  -DbHost minti9 `
  -DbPort 5432 `
  -DbName tempo `
  -DbUser tempo `
  -DbPassword "password"
```

[Windows jpackage deployment guide →](docs/guides/windows-jpackage-deployment.md)

## Roadmap

### ✅ Phase 1: Core Foundation (Complete)

- [x] Domain model and repositories
- [x] Text extraction with Apache Tika (400+ formats)
- [x] Rich metadata extraction
- [x] File system crawling with pattern matching
- [x] Incremental crawl (timestamp-based change detection)
- [x] PostgreSQL full-text search with GIN indexes
- [x] Sentence-level chunking
- [x] SKIP folder optimization (children not enumerated)
- [x] Overlapping crawl detection

### ✅ Phase 2: NLP & Multi-Source (Complete)

- [x] Stanford CoreNLP integration
- [x] Named entity recognition (NER)
- [x] Part-of-speech tagging with lemmatization
- [x] Sentiment analysis and dependency parsing
- [x] NLP auto-trigger after crawl
- [x] NLP results in search UI (sentiment filter, entity facets)
- [x] Email crawling (IMAP, per-account scheduling, orchestrator integration)
- [x] Firefox + Chrome/Chromium bookmark/history integration (Edge not yet)

### ✅ Phase 2.5: Remote Crawling (Complete)

- [x] Remote crawler CLI (Windows/Linux) with server-driven classification
- [x] Remote-crawl API (bootstrap, sessions, task queue)

### ✅ Phase 3: Semantic Search (Complete)

- [x] Vector embeddings (pgvector, Ollama `mxbai-embed-large`)
- [x] Semantic similarity search
- [x] Hybrid keyword + semantic search (RRF)
- [ ] Document summarization (unscheduled)
- [ ] Query understanding (unscheduled)

### 🚧 Phase 4: Production Hardening (In Progress)

- [x] Advanced search UI (autocomplete, filters, facets)
- [x] Prometheus metrics and Grafana dashboard
- [ ] User management / RBAC
- [ ] Scalability (pool tuning, caching, async queues)
- [ ] Log aggregation, production deployment/backup scripts
- [ ] Cloud storage connectors (S3, Drive, Dropbox)
- [ ] File system event watching and real-time index updates

## Documentation

- **[Guides](docs/guides/)**: Step-by-step tutorials for common tasks
  - [Adding Entities](docs/guides/adding-entities.md)
  - [Batch Jobs](docs/guides/batch-jobs.md)
  - [Custom Validation](docs/guides/validation.md)
- **[Architecture](docs/architecture/)**: Design decisions and module structure
  - [Module Design](docs/architecture/module-design.md)
  - [ADR-001: Kotlin](docs/architecture/decisions/001-use-kotlin.md)
  - [ADR-002: Spring Modulith](docs/architecture/decisions/002-spring-modulith.md)
  - [ADR-003: Apache Tika](docs/architecture/decisions/003-apache-tika.md)
- **[Reference](docs/reference/)**: Commands, configuration, troubleshooting
  - [Commands Reference](docs/reference/commands.md)
  - [Troubleshooting Guide](docs/reference/troubleshooting.md)
- **[CLAUDE.md](CLAUDE.md)**: Context for AI-assisted development

## Testing

### Test Types

```bash
# Run all tests
./gradlew test

# Run with coverage
./gradlew test jacocoTestReport
open build/reports/jacoco/test/html/index.html

# Run the root Modulith documentation test
./gradlew :test --tests com.oconeco.spring_search_tempo.ModularityTest
```

### Testcontainers

Integration tests use [Testcontainers](https://testcontainers.com/) for PostgreSQL. Due to the reuse flag, containers persist between runs for faster execution. Stop manually if needed:

```bash
docker stop $(docker ps -q --filter ancestor=postgres:18.0)
```

The `ModularityTest` verifies module boundaries and generates documentation in `build/spring-modulith-docs/`.

## Build

Build the application using:

```bash
./gradlew clean build
```

Run with a specific profile:

```bash
java -Dspring.profiles.active=production \
     -jar ./build/libs/spring-search-tempo-<version>.jar
```

Build Docker image:

```bash
./gradlew bootBuildImage --imageName=com.oconeco/spring-search-tempo
```

## Contributing

Contributions welcome! Please:

1. Fork the repository
2. Create a feature branch (`git checkout -b feature/amazing-feature`)
3. Commit your changes (`git commit -m 'Add amazing feature'`)
4. Push to the branch (`git push origin feature/amazing-feature`)
5. Open a Pull Request

**Development Guidelines**:
- Follow Kotlin coding conventions
- Add tests for new features
- Run `./gradlew :test --tests com.oconeco.spring_search_tempo.ModularityTest` to regenerate Modulith docs
- Update documentation as needed

## Troubleshooting

**Port already in use**:
```bash
lsof -i :8086
kill -9 <PID>
```

**Can't connect to PostgreSQL**:
```bash
docker compose up -d
docker compose logs postgres
```

**Batch job already complete**:
```bash
# Clear batch metadata
psql -h localhost -p 5433 -U postgres -d spring_search_tempo
DELETE FROM batch_job_execution;
```

[Complete troubleshooting guide →](docs/reference/troubleshooting.md)

## Further Reading

- [Gradle User Manual](https://docs.gradle.org/)
- [Spring Boot Reference](https://docs.spring.io/spring-boot/docs/current/reference/htmlsingle/)
- [Spring Data JPA Reference](https://docs.spring.io/spring-data/jpa/reference/jpa.html)
- [Spring Modulith Documentation](https://docs.spring.io/spring-modulith/reference/)
- [Kotlin for Spring Developers](https://spring.io/guides/tutorials/spring-boot-kotlin)
- [Apache Tika Documentation](https://tika.apache.org/documentation.html)
- [Thymeleaf Documentation](https://www.thymeleaf.org/documentation.html)
- [HTMX in a Nutshell](https://htmx.org/docs/)
- [Local: Thymeleaf + HTMX + SpEL Notes](docs/guides/thymeleaf-htmx-spel-notes.md)
- [Local: Thymeleaf + HTMX + SpEL UI Development Guide](docs/guides/thymeleaf-htmx-spel-ui-development-guide.md)
- [Local: Portable Thymeleaf/HTMX Style Pack](docs/guides/portable-thymeleaf-htmx-style-pack.md)
- [Local: Dev HTTPS Reverse Proxy Guide](docs/guides/dev-https-reverse-proxy.md)

## License

This project is licensed under the MIT License - see the [LICENSE](LICENSE) file for details.

## Acknowledgments

- [Spring Boot](https://spring.io/projects/spring-boot) - Application framework
- [Spring Modulith](https://spring.io/projects/spring-modulith) - Modular architecture
- [Apache Tika](https://tika.apache.org/) - Text extraction
- [Kotlin](https://kotlinlang.org/) - Programming language
- [PostgreSQL](https://www.postgresql.org/) - Database
- [Testcontainers](https://testcontainers.com/) - Testing infrastructure
- [Bootify.io](https://bootify.io/) - Initial project generation

## Contact

**Project Lead**: Sean

**Repository**: [https://github.com/seanoc5/spring-search-tempo](https://github.com/seanoc5/spring-search-tempo)

**Issues**: [GitHub Issues](https://github.com/seanoc5/spring-search-tempo/issues)

---

Built with ❤️ using Kotlin and Spring Boot
