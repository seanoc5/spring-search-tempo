package com.oconeco.spring_search_tempo.base.service

import java.security.MessageDigest

/**
 * Pure helpers for email thread reconstruction (issue #207).
 *
 * A thread id is the Message-ID of the thread's root message:
 *  1. first entry of `References` (RFC 5322: oldest ancestor first),
 *  2. else `In-Reply-To` (the parent, root as far as we can tell),
 *  3. else the message's own Message-ID (it starts a thread),
 *  4. else, only when all three headers are missing, a synthetic
 *     `subj:<hash>` of the normalized subject plus sender/recipients.
 */
object EmailThreading {

    private val ID_TOKEN = Regex("<[^<>\\s]+>")
    private val SUBJECT_PREFIX = Regex("^\\s*((re|fw|fwd|aw|sv)\\s*(\\[\\d+])?\\s*:\\s*)+", RegexOption.IGNORE_CASE)

    /** Message-ID tokens (`<a@b>`) in a header value, falling back to the bare trimmed value. */
    fun extractIds(header: String?): List<String> {
        if (header.isNullOrBlank()) return emptyList()
        val tokens = ID_TOKEN.findAll(header).map { it.value }.toList()
        if (tokens.isNotEmpty()) return tokens
        val bare = header.trim()
        return if (bare.any { it.isWhitespace() }) emptyList() else listOf(bare)
    }

    /** First Message-ID in a single-valued header such as In-Reply-To. */
    fun firstId(header: String?): String? = extractIds(header).firstOrNull()

    /**
     * References as stored: a JSON array of ids (what the quick-sync processor writes) or a
     * whitespace-separated header value.
     */
    fun parseReferences(stored: String?): List<String> {
        if (stored.isNullOrBlank()) return emptyList()
        val ids = ID_TOKEN.findAll(stored).map { it.value }.toList()
        if (ids.isNotEmpty()) return ids
        return stored.trim().removePrefix("[").removeSuffix("]")
            .split(',', ' ', '\n', '\t').map { it.trim().trim('"') }.filter { it.isNotEmpty() }
    }

    /** Drops reply/forward prefixes and collapses whitespace/case. */
    fun normalizeSubject(subject: String?): String =
        subject.orEmpty().replace(SUBJECT_PREFIX, "").trim().replace(Regex("\\s+"), " ").lowercase()

    /**
     * Thread id from headers alone. [participants] feeds only the no-headers fallback.
     * Returns null when there is nothing to key on (no ids and a blank subject).
     */
    fun computeThreadId(
        messageId: String?,
        inReplyTo: String?,
        references: String?,
        subject: String?,
        participants: Collection<String?> = emptyList()
    ): String? {
        parseReferences(references).firstOrNull()?.let { return it }
        firstId(inReplyTo)?.let { return it }
        firstId(messageId)?.let { return it }
        val subj = normalizeSubject(subject)
        if (subj.isEmpty()) return null
        val key = subj + "|" + participants.filterNotNull().map { it.trim().lowercase() }.filter { it.isNotEmpty() }.sorted().joinToString(",")
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
        return "subj:" + digest.take(12).joinToString("") { "%02x".format(it) }
    }
}
