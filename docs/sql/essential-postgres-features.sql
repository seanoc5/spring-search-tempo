-- =============================================================================
-- essential-postgres-features.sql
-- =============================================================================
-- PostgreSQL-specific features that JPA ddl-auto cannot create.
-- Run this AFTER the application starts with ddl-auto: update.
--
-- Usage:
--   1. Drop and recreate database (fresh start):
--      PGPASSWORD=password psql -h minti9 -U postgres -c "DROP DATABASE IF EXISTS tempo;"
--      PGPASSWORD=password psql -h minti9 -U postgres -c "CREATE DATABASE tempo OWNER tempo;"
--
--   2. Start application (creates schema via JPA):
--      ./gradlew bootRun
--
--   3. Apply this file (PostgreSQL-specific features):
--      PGPASSWORD=password psql -h minti9 -U tempo -d tempo -f docs/sql/essential-postgres-features.sql
--
-- Contents:
--   1. Spring Session & Remember-Me tables
--   2. pgvector extension
--   3. Full-text search (GENERATED columns + GIN indexes)
--   4. Vector similarity search (HNSW index)
--   5. Custom search functions
--   6. Performance indexes
--   7. Materialized views
--   8. CHECK constraints for enums
--   9. Seed data (optional)
--
-- =============================================================================

\set ON_ERROR_STOP on
\echo '=== Applying PostgreSQL-specific features ==='

-- =============================================================================
-- 1. SPRING SESSION & REMEMBER-ME TABLES
-- =============================================================================
-- These tables are required by Spring Session JDBC and Spring Security's
-- persistent remember-me feature. JPA does not create them because they are
-- not JPA entities.
-- =============================================================================
\echo '>>> Creating Spring Session and Remember-Me tables...'

CREATE TABLE IF NOT EXISTS SPRING_SESSION (
    PRIMARY_ID CHAR(36) NOT NULL,
    SESSION_ID CHAR(36) NOT NULL,
    CREATION_TIME BIGINT NOT NULL,
    LAST_ACCESS_TIME BIGINT NOT NULL,
    MAX_INACTIVE_INTERVAL INT NOT NULL,
    EXPIRY_TIME BIGINT NOT NULL,
    PRINCIPAL_NAME VARCHAR(100),
    CONSTRAINT SPRING_SESSION_PK PRIMARY KEY (PRIMARY_ID)
);

CREATE UNIQUE INDEX IF NOT EXISTS SPRING_SESSION_IX1 ON SPRING_SESSION (SESSION_ID);
CREATE INDEX IF NOT EXISTS SPRING_SESSION_IX2 ON SPRING_SESSION (EXPIRY_TIME);
CREATE INDEX IF NOT EXISTS SPRING_SESSION_IX3 ON SPRING_SESSION (PRINCIPAL_NAME);

CREATE TABLE IF NOT EXISTS SPRING_SESSION_ATTRIBUTES (
    SESSION_PRIMARY_ID CHAR(36) NOT NULL,
    ATTRIBUTE_NAME VARCHAR(200) NOT NULL,
    ATTRIBUTE_BYTES BYTEA NOT NULL,
    CONSTRAINT SPRING_SESSION_ATTRIBUTES_PK PRIMARY KEY (SESSION_PRIMARY_ID, ATTRIBUTE_NAME),
    CONSTRAINT SPRING_SESSION_ATTRIBUTES_FK FOREIGN KEY (SESSION_PRIMARY_ID) REFERENCES SPRING_SESSION(PRIMARY_ID) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS persistent_logins (
    username VARCHAR(64) NOT NULL,
    series VARCHAR(64) PRIMARY KEY,
    token VARCHAR(64) NOT NULL,
    last_used TIMESTAMP NOT NULL
);

CREATE INDEX IF NOT EXISTS persistent_logins_username_idx ON persistent_logins (username);

-- =============================================================================
-- 2. EXTENSIONS
-- =============================================================================
\echo '>>> Enabling PostgreSQL extensions...'

CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS pg_trgm;  -- For search suggestions/autocomplete

-- =============================================================================
-- 3. FULL-TEXT SEARCH: GENERATED COLUMNS
-- =============================================================================
-- JPA creates fts_vector as a regular bytea column. We need to replace it with
-- PostgreSQL GENERATED ALWAYS AS tsvector columns for automatic FTS indexing.
-- =============================================================================
\echo '>>> Setting up FTS GENERATED columns...'

-- FSFile: Drop JPA-created column and recreate as GENERATED
ALTER TABLE fs_file DROP COLUMN IF EXISTS fts_vector CASCADE;

ALTER TABLE fs_file ADD COLUMN fts_vector tsvector GENERATED ALWAYS AS (
    setweight(to_tsvector('english', coalesce(title, '')), 'A') ||
    setweight(to_tsvector('english', coalesce(author, '')), 'B') ||
    setweight(to_tsvector('english', coalesce(subject, '')), 'B') ||
    setweight(to_tsvector('english', coalesce(keywords, '')), 'B') ||
    setweight(to_tsvector('english', coalesce(substring(body_text, 1, 250000), '')), 'C') ||
    setweight(to_tsvector('english', coalesce(label, '')), 'D')
) STORED;

COMMENT ON COLUMN fs_file.fts_vector IS 'Auto-generated FTS vector with weighted fields (A: title, B: metadata, C: body first 250KB, D: label)';

-- ContentChunks: Drop JPA-created column and recreate with NLP-enhanced fields
ALTER TABLE content_chunks DROP COLUMN IF EXISTS fts_vector CASCADE;

ALTER TABLE content_chunks ADD COLUMN fts_vector tsvector GENERATED ALWAYS AS (
    setweight(to_tsvector('english', coalesce(replace(nouns, ',', ' '), '')), 'A') ||
    setweight(to_tsvector('english', coalesce(replace(verbs, ',', ' '), '')), 'B') ||
    setweight(to_tsvector('english', coalesce(text, '')), 'C')
) STORED;

COMMENT ON COLUMN content_chunks.fts_vector IS 'Auto-generated FTS vector with NLP-enhanced fields (A: nouns, B: verbs, C: text)';

-- =============================================================================
-- 4. FULL-TEXT SEARCH: GIN INDEXES
-- =============================================================================
\echo '>>> Creating FTS GIN indexes...'

CREATE INDEX IF NOT EXISTS idx_fs_file_fts ON fs_file USING GIN(fts_vector);
CREATE INDEX IF NOT EXISTS idx_content_chunks_fts ON content_chunks USING GIN(fts_vector);
CREATE INDEX IF NOT EXISTS idx_browser_bookmark_fts ON browser_bookmark USING GIN(fts_vector);
CREATE INDEX IF NOT EXISTS idx_browser_bookmark_folder_path ON browser_bookmark (folder_path);
CREATE INDEX IF NOT EXISTS idx_bookmark_tag_name ON bookmark_tag (name);

-- NLP field indexes
CREATE INDEX IF NOT EXISTS idx_content_chunks_sentiment ON content_chunks(sentiment);
CREATE INDEX IF NOT EXISTS idx_content_chunks_nlp_processed ON content_chunks(nlp_processed_at);

-- =============================================================================
-- 5. VECTOR SIMILARITY: HNSW INDEX
-- =============================================================================
-- HNSW (Hierarchical Navigable Small World) provides fast approximate nearest
-- neighbor search for semantic/embedding queries.
-- =============================================================================
\echo '>>> Creating HNSW vector index...'

-- Drop existing index if present (in case dimensions changed)
DROP INDEX IF EXISTS content_chunks_embedding_hnsw_idx;

CREATE INDEX IF NOT EXISTS content_chunks_embedding_hnsw_idx
    ON content_chunks
    USING hnsw (embedding vector_cosine_ops)
    WITH (m = 16, ef_construction = 64);

-- Partial index for efficiency (only index rows with embeddings)
CREATE INDEX IF NOT EXISTS content_chunks_embedding_not_null_idx
    ON content_chunks (id)
    WHERE embedding IS NOT NULL;

-- Document-level (file) embedding, issue #168: L2-normalized mean of the file's
-- chunk embeddings. Columns are created by JPA/Flyway (V16); the partial HNSW
-- index below serves file-level K-NN ("find similar files").
COMMENT ON COLUMN fs_file.embedding IS 'Document-level embedding: L2-normalized mean pooling of chunk embeddings (v1)';

CREATE INDEX IF NOT EXISTS fs_file_embedding_hnsw_idx
    ON fs_file
    USING hnsw (embedding vector_cosine_ops)
    WITH (m = 16, ef_construction = 64)
    WHERE embedding IS NOT NULL;

-- Query-expansion vocabulary, issue #209: the table is created by JPA/Flyway (V20);
-- the partial HNSW index serves the nearest-term lookup at query time.
CREATE INDEX IF NOT EXISTS search_term_vocab_embedding_hnsw_idx
    ON search_term_vocab
    USING hnsw (embedding vector_cosine_ops)
    WITH (m = 16, ef_construction = 64)
    WHERE embedding IS NOT NULL;

-- =============================================================================
-- 6. CUSTOM SEARCH FUNCTIONS
-- =============================================================================
\echo '>>> Creating search functions...'

-- Full-text search across fs_file and content_chunks
DROP FUNCTION IF EXISTS search_full_text(TEXT, INTEGER, INTEGER);

CREATE OR REPLACE FUNCTION search_full_text(
    search_query TEXT,
    limit_results INTEGER DEFAULT 20,
    offset_results INTEGER DEFAULT 0
) RETURNS TABLE (
    source_table TEXT,
    id BIGINT,
    uri TEXT,
    label TEXT,
    snippet TEXT,
    rank REAL
) AS $$
BEGIN
    RETURN QUERY
    -- Search in fs_file
    SELECT
        'fs_file'::TEXT as source_table,
        f.id,
        f.uri,
        f.label,
        ts_headline('english', COALESCE(f.body_text, f.label),
                    to_tsquery('english', search_query),
                    'MaxWords=50, MinWords=20, MaxFragments=1') as snippet,
        ts_rank(f.fts_vector, to_tsquery('english', search_query)) as rank
    FROM fs_file f
    WHERE f.fts_vector @@ to_tsquery('english', search_query)

    UNION ALL

    -- Search in content_chunks
    SELECT
        'content_chunks'::TEXT as source_table,
        c.id,
        COALESCE(f.uri, 'unknown') as uri,
        COALESCE(f.label, 'Chunk #' || c.chunk_number) as label,
        ts_headline('english', COALESCE(c.text, ''),
                    to_tsquery('english', search_query),
                    'MaxWords=50, MinWords=20, MaxFragments=1') as snippet,
        ts_rank(c.fts_vector, to_tsquery('english', search_query)) as rank
    FROM content_chunks c
    LEFT JOIN fs_file f ON c.concept_id = f.id
    WHERE c.fts_vector @@ to_tsquery('english', search_query)

    ORDER BY rank DESC
    LIMIT limit_results
    OFFSET offset_results;
END;
$$ LANGUAGE plpgsql;

COMMENT ON FUNCTION search_full_text IS 'Full-text search across fs_file and content_chunks with ranking';

-- Sentiment-filtered search for content chunks
DROP FUNCTION IF EXISTS search_chunks_with_sentiment(TEXT, TEXT, INTEGER, INTEGER);

CREATE OR REPLACE FUNCTION search_chunks_with_sentiment(
    search_query TEXT,
    sentiment_filter TEXT DEFAULT NULL,
    limit_results INTEGER DEFAULT 20,
    offset_results INTEGER DEFAULT 0
) RETURNS TABLE (
    id BIGINT,
    uri TEXT,
    label TEXT,
    snippet TEXT,
    rank REAL,
    sentiment TEXT,
    sentiment_score DOUBLE PRECISION,
    named_entities TEXT
) AS $$
BEGIN
    RETURN QUERY
    SELECT
        c.id,
        COALESCE(f.uri, 'unknown') as uri,
        COALESCE(f.label, 'Chunk #' || c.chunk_number) as label,
        ts_headline('english', COALESCE(c.text, ''),
                    to_tsquery('english', search_query),
                    'MaxWords=50, MinWords=20, MaxFragments=1') as snippet,
        ts_rank(c.fts_vector, to_tsquery('english', search_query)) as rank,
        c.sentiment,
        c.sentiment_score,
        c.named_entities
    FROM content_chunks c
    LEFT JOIN fs_file f ON c.concept_id = f.id
    WHERE c.fts_vector @@ to_tsquery('english', search_query)
      AND (sentiment_filter IS NULL OR c.sentiment = sentiment_filter)
    ORDER BY rank DESC
    LIMIT limit_results
    OFFSET offset_results;
END;
$$ LANGUAGE plpgsql;

COMMENT ON FUNCTION search_chunks_with_sentiment IS 'Search content chunks with optional sentiment filtering and NLP-enhanced ranking';

-- Search suggestions using trigram similarity
DROP FUNCTION IF EXISTS search_suggest(TEXT, INTEGER);

CREATE OR REPLACE FUNCTION search_suggest(
    partial_query TEXT,
    limit_results INTEGER DEFAULT 10
) RETURNS TABLE (
    term TEXT,
    source TEXT,
    similarity REAL
) AS $$
BEGIN
    -- Return terms similar to the partial query from titles, labels, and authors
    RETURN QUERY
    WITH candidates AS (
        -- File titles
        SELECT DISTINCT
            f.title as term,
            'title' as source,
            similarity(f.title, partial_query) as sim
        FROM fs_file f
        WHERE f.title IS NOT NULL
          AND f.title % partial_query  -- trigram similarity operator
          AND length(f.title) > 2

        UNION ALL

        -- File labels (filenames)
        SELECT DISTINCT
            f.label as term,
            'label' as source,
            similarity(f.label, partial_query) as sim
        FROM fs_file f
        WHERE f.label IS NOT NULL
          AND f.label % partial_query
          AND length(f.label) > 2

        UNION ALL

        -- Authors
        SELECT DISTINCT
            f.author as term,
            'author' as source,
            similarity(f.author, partial_query) as sim
        FROM fs_file f
        WHERE f.author IS NOT NULL
          AND f.author % partial_query
          AND length(f.author) > 2

        UNION ALL

        -- Keywords
        SELECT DISTINCT
            f.keywords as term,
            'keywords' as source,
            similarity(f.keywords, partial_query) as sim
        FROM fs_file f
        WHERE f.keywords IS NOT NULL
          AND f.keywords % partial_query
          AND length(f.keywords) > 2
    )
    SELECT c.term, c.source, c.sim
    FROM candidates c
    WHERE c.sim > 0.1
    ORDER BY c.sim DESC
    LIMIT limit_results;
END;
$$ LANGUAGE plpgsql;

COMMENT ON FUNCTION search_suggest IS 'Autocomplete suggestions using trigram similarity on titles, labels, authors, keywords';

-- =============================================================================
-- 7. PERFORMANCE INDEXES
-- =============================================================================
\echo '>>> Creating performance indexes...'

-- Trigram indexes for search suggestions/autocomplete
CREATE INDEX IF NOT EXISTS idx_fs_file_title_trgm ON fs_file USING GIN(title gin_trgm_ops);
CREATE INDEX IF NOT EXISTS idx_fs_file_label_trgm ON fs_file USING GIN(label gin_trgm_ops);
CREATE INDEX IF NOT EXISTS idx_fs_file_author_trgm ON fs_file USING GIN(author gin_trgm_ops);
CREATE INDEX IF NOT EXISTS idx_fs_file_keywords_trgm ON fs_file USING GIN(keywords gin_trgm_ops);

-- Job run lookups (for file/folder browsing by crawl config)
CREATE INDEX IF NOT EXISTS idx_fs_file_job_run_id ON fs_file(job_run_id);
CREATE INDEX IF NOT EXISTS idx_fs_folder_job_run_id ON fs_folder(job_run_id);
CREATE INDEX IF NOT EXISTS idx_job_run_crawl_config_id ON job_run(crawl_config_id);

-- Discovery observation indexes (tables are created by JPA before this script runs)
CREATE INDEX IF NOT EXISTS idx_discovery_rule_enabled ON discovery_classification_rule(enabled);
CREATE INDEX IF NOT EXISTS idx_discovery_rule_group ON discovery_classification_rule(rule_group);

-- =============================================================================
-- 8. MATERIALIZED VIEW: SEARCH STATISTICS
-- =============================================================================
\echo '>>> Creating search statistics view...'

DROP MATERIALIZED VIEW IF EXISTS search_stats CASCADE;

CREATE MATERIALIZED VIEW search_stats AS
SELECT
    'fs_file' as table_name,
    COUNT(*) as total_documents,
    COUNT(fts_vector) as indexed_documents,
    SUM(LENGTH(body_text)) as total_text_bytes
FROM fs_file
UNION ALL
SELECT
    'content_chunks' as table_name,
    COUNT(*) as total_documents,
    COUNT(fts_vector) as indexed_documents,
    SUM(LENGTH(text)) as total_text_bytes
FROM content_chunks;

CREATE UNIQUE INDEX IF NOT EXISTS idx_search_stats_table ON search_stats(table_name);

-- Refresh function for the materialized view
CREATE OR REPLACE FUNCTION refresh_search_stats()
RETURNS void AS $$
BEGIN
    REFRESH MATERIALIZED VIEW CONCURRENTLY search_stats;
END;
$$ LANGUAGE plpgsql;

-- =============================================================================
-- 9. CHECK CONSTRAINTS FOR ENUMS
-- =============================================================================
-- JPA @Enumerated creates VARCHAR columns but not CHECK constraints.
-- These ensure database-level validation of enum values.
-- =============================================================================
\echo '>>> Adding CHECK constraints...'

-- FSFolder analysis_status
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint WHERE conname = 'fs_folder_analysis_status_check'
    ) THEN
        ALTER TABLE fs_folder
            ADD CONSTRAINT fs_folder_analysis_status_check
            CHECK (analysis_status IN ('SKIP', 'LOCATE', 'INDEX', 'ANALYZE', 'SEMANTIC'));
    END IF;
END $$;

-- FSFile analysis_status
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint WHERE conname = 'fs_file_analysis_status_check'
    ) THEN
        ALTER TABLE fs_file
            ADD CONSTRAINT fs_file_analysis_status_check
            CHECK (analysis_status IN ('SKIP', 'LOCATE', 'INDEX', 'ANALYZE', 'SEMANTIC'));
    END IF;
END $$;

-- CrawlConfig crawl_mode (if column exists)
DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_name = 'crawl_config' AND column_name = 'crawl_mode'
    ) AND NOT EXISTS (
        SELECT 1 FROM pg_constraint WHERE conname = 'crawl_config_crawl_mode_check'
    ) THEN
        ALTER TABLE crawl_config
            ADD CONSTRAINT crawl_config_crawl_mode_check
            CHECK (crawl_mode IN ('ENFORCE', 'DISCOVERY'));
    END IF;
END $$;

-- DiscoveredFolder suggested_status (if table exists)
DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM information_schema.tables WHERE table_name = 'discovered_folder'
    ) AND NOT EXISTS (
        SELECT 1 FROM pg_constraint WHERE conname = 'discovered_folder_suggested_status_check'
    ) THEN
        ALTER TABLE discovered_folder
            ADD CONSTRAINT discovered_folder_suggested_status_check
            CHECK (
                suggested_status IS NULL
                OR suggested_status IN ('SKIP', 'LOCATE', 'INDEX', 'ANALYZE', 'SEMANTIC', 'UNKNOWN')
            );
    END IF;
END $$;

-- CrawlDiscoveryFolderObs detected_folder_type (if table exists)
DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM information_schema.tables WHERE table_name = 'crawl_discovery_folder_obs'
    ) AND NOT EXISTS (
        SELECT 1 FROM pg_constraint WHERE conname = 'crawl_discovery_folder_obs_type_check'
    ) THEN
        ALTER TABLE crawl_discovery_folder_obs
            ADD CONSTRAINT crawl_discovery_folder_obs_type_check
            CHECK (detected_folder_type IS NULL OR detected_folder_type IN (
                'SOURCE_CODE', 'DOCUMENTATION', 'OFFICE_DOCS', 'MEDIA',
                'DATA', 'CONFIG', 'BUILD_ARTIFACTS', 'MIXED', 'UNKNOWN'
            ));
    END IF;
END $$;

-- ConceptHierarchy source_system (if table exists)
DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM information_schema.tables WHERE table_name = 'concept_hierarchy'
    ) AND NOT EXISTS (
        SELECT 1 FROM pg_constraint WHERE conname = 'concept_hierarchy_source_system_check'
    ) THEN
        ALTER TABLE concept_hierarchy
            ADD CONSTRAINT concept_hierarchy_source_system_check
            CHECK (source_system IN ('OCONECO', 'OPENALEX'));
    END IF;
END $$;

-- =============================================================================
-- 10. SEED DATA (Optional)
-- =============================================================================
-- Uncomment to include seed data on fresh installs.
-- =============================================================================

-- \echo '>>> Applying seed data...'
-- \ir archive/012-seed-crawl-configs.sql
-- \ir archive/034-seed-user-ownership.sql

-- =============================================================================
-- DONE
-- =============================================================================
\echo ''
\echo '=== PostgreSQL features applied successfully ==='
\echo ''
\echo 'Next steps:'
\echo '  - Optionally run seed data: psql -f docs/sql/archive/012-seed-crawl-configs.sql'
\echo '  - Refresh search stats: SELECT refresh_search_stats();'
\echo ''
