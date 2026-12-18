-- V19: Issue #207 — email thread reconstruction.
--
-- The threading columns already exist on email_message (created by JPA ddl-auto),
-- but In-Reply-To / References were never stored and thread_id was never filled.
-- thread_id = Message-ID of the thread's root (see EmailThreading). Existing rows
-- are filled by EmailMessageService.backfillThreadIds (POST /api/admin/backfill-email-threads).
-- Idempotent; no CONCURRENTLY.

ALTER TABLE email_message
    ADD COLUMN IF NOT EXISTS in_reply_to text,
    ADD COLUMN IF NOT EXISTS thread_references text,
    ADD COLUMN IF NOT EXISTS thread_id text;

CREATE INDEX IF NOT EXISTS idx_email_message_thread_id
    ON email_message (thread_id)
    WHERE thread_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_email_message_in_reply_to
    ON email_message (in_reply_to)
    WHERE in_reply_to IS NOT NULL;
