package com.oconeco.spring_search_tempo.base.service

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class EmailThreadingTest {

    @Test
    fun `references first entry is the root`() {
        val id = EmailThreading.computeThreadId(
            "<c@x>", "<b@x>", "[\"<a@x>\",\"<b@x>\"]", "Re: hi"
        )
        assertThat(id).isEqualTo("<a@x>")
    }

    @Test
    fun `in-reply-to used when references missing, own id when neither`() {
        assertThat(EmailThreading.computeThreadId("<b@x>", " <a@x> (comment)", null, "Re: hi")).isEqualTo("<a@x>")
        assertThat(EmailThreading.computeThreadId("<a@x>", null, null, "hi")).isEqualTo("<a@x>")
    }

    @Test
    fun `subject plus participants fallback only without any ids and ignores Re prefixes`() {
        val a = EmailThreading.computeThreadId(null, null, null, "Hello  World", listOf("a@x", "b@x"))
        val b = EmailThreading.computeThreadId(null, null, null, "RE: Fwd: hello world", listOf("b@x", "a@x"))
        val other = EmailThreading.computeThreadId(null, null, null, "different", listOf("a@x", "b@x"))
        assertThat(a).startsWith("subj:").isEqualTo(b).isNotEqualTo(other)
    }

    @Test
    fun `nothing to key on gives null`() {
        assertThat(EmailThreading.computeThreadId(null, null, null, "  ")).isNull()
    }
}
