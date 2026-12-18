package com.oconeco.spring_search_tempo.web.controller

import com.icegreen.greenmail.junit5.GreenMailExtension
import com.icegreen.greenmail.util.GreenMailUtil
import com.oconeco.spring_search_tempo.SpringSearchTempoApplication
import com.oconeco.spring_search_tempo.base.EmailMessageService
import com.oconeco.spring_search_tempo.base.config.BaseIT
import com.oconeco.spring_search_tempo.base.domain.EmailAccount
import com.oconeco.spring_search_tempo.base.domain.EmailProvider
import com.oconeco.spring_search_tempo.base.repos.EmailAccountRepository
import com.oconeco.spring_search_tempo.base.repos.EmailMessageRepository
import com.oconeco.spring_search_tempo.base.service.email.EmailTestFixtures
import com.oconeco.spring_search_tempo.batch.emailcrawl.EmailQuickSyncProcessor
import com.oconeco.spring_search_tempo.batch.emailcrawl.ImapMessageWrapper
import jakarta.mail.Folder
import jakarta.mail.Session
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeMessage
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.util.Properties

/**
 * Issue #207: GreenMail delivers a root, a reply (In-Reply-To + References), a reply-to-reply
 * carrying only In-Reply-To, and an unrelated message. They go
 * through the real quick-sync header processor and the email service; the first three must
 * share a thread id, the fourth stand alone, and the detail page must show the thread panel.
 */
@SpringBootTest(classes = [SpringSearchTempoApplication::class])
@AutoConfigureMockMvc
@DisplayName("Email thread reconstruction + thread panel (issue #207)")
class EmailThreadViewIT : BaseIT() {

    companion object {
        @JvmField
        @RegisterExtension
        val greenMail: GreenMailExtension = EmailTestFixtures.imapExtension()
    }

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var emailMessageService: EmailMessageService
    @Autowired lateinit var emailMessageRepository: EmailMessageRepository
    @Autowired lateinit var emailAccountRepository: EmailAccountRepository

    private val mailUser by lazy {
        greenMail.setUser(EmailTestFixtures.DEFAULT_USER, EmailTestFixtures.DEFAULT_USER, EmailTestFixtures.DEFAULT_PASSWORD)
    }

    private fun deliver(
        messageId: String, subject: String, inReplyTo: String? = null, references: String? = null
    ) {
        val session = GreenMailUtil.getSession(EmailTestFixtures.IMAP)
        // Jakarta Mail's saveChanges() (run on delivery) regenerates Message-ID; pin ours.
        val msg = object : MimeMessage(session) {
            override fun updateMessageID() { /* keep the Message-ID header we set */ }
        }.apply {
            setFrom(InternetAddress("sender@example.com"))
            setRecipients(jakarta.mail.Message.RecipientType.TO, EmailTestFixtures.DEFAULT_USER)
            setSubject(subject)
            setText("body of $subject")
            setHeader("Message-ID", messageId)
            inReplyTo?.let { setHeader("In-Reply-To", it) }
            references?.let { setHeader("References", it) }
        }
        mailUser.deliver(msg)
    }

    @Test
    fun `three related messages share a thread, the unrelated one is alone, detail page shows panel`() {
        deliver("<root@t.example>", "Project kickoff")
        deliver("<reply1@t.example>", "Re: Project kickoff", "<root@t.example>", "<root@t.example>")
        // Reply-to-reply from a client that only sets In-Reply-To (parent chain must be followed)
        deliver("<reply2@t.example>", "Re: Re: Project kickoff", "<reply1@t.example>")
        deliver("<other@t.example>", "Lunch on Friday")

        val account = emailAccountRepository.save(EmailAccount().apply {
            email = EmailTestFixtures.DEFAULT_USER
            uri = "email://thread-test"
            provider = EmailProvider.GENERIC_IMAP
            imapHost = "localhost"
            imapPort = 3143
            useSsl = false
            enabled = true
            version = 1L
        })

        val props = Properties().apply { put("mail.store.protocol", "imap") }
        val store = Session.getInstance(props).getStore("imap")
        store.connect("localhost", greenMail.imap.port, EmailTestFixtures.DEFAULT_USER, EmailTestFixtures.DEFAULT_PASSWORD)
        val dtos = try {
            val inbox = store.getFolder("INBOX").also { it.open(Folder.READ_ONLY) }
            val processor = EmailQuickSyncProcessor()
            inbox.messages.mapIndexed { i, m ->
                processor.process(ImapMessageWrapper(m, i + 1L, "INBOX", account.id!!))!!
            }
        } finally {
            store.close()
        }
        assertThat(dtos).hasSize(4)
        emailMessageService.createBulk(dtos)

        val byId = emailMessageRepository.findAll().associateBy { it.messageId }
        val root = byId["<root@t.example>"]!!
        val r1 = byId["<reply1@t.example>"]!!
        val r2 = byId["<reply2@t.example>"]!!
        val other = byId["<other@t.example>"]!!

        assertThat(setOf(root.threadId, r1.threadId, r2.threadId)).containsExactly("<root@t.example>")
        assertThat(other.threadId).isEqualTo("<other@t.example>")
        assertThat(r1.threadReferences).contains("<root@t.example>")

        assertThat(emailMessageService.getThreadMessages(root.id!!).map { it.id })
            .containsExactlyInAnyOrder(r1.id, r2.id)
        assertThat(emailMessageService.getThreadMessages(other.id!!)).isEmpty()

        val body = mockMvc.perform(get("/emailMessages/{id}", r1.id).with(user(LOGIN).roles("USER")))
            .andExpect(status().isOk).andReturn().response.contentAsString
        assertThat(body).contains("thread-panel")
        assertThat(body).contains("/emailMessages/${root.id}").contains("/emailMessages/${r2.id}")
        assertThat(body).doesNotContain("/emailMessages/${other.id}\"")

        val lonely = mockMvc.perform(get("/emailMessages/{id}", other.id).with(user(LOGIN).roles("USER")))
            .andExpect(status().isOk).andReturn().response.contentAsString
        assertThat(lonely).doesNotContain("thread-panel")
    }

    @Test
    fun `backfill threads messages stored without a thread id`() {
        val account = emailAccountRepository.save(EmailAccount().apply {
            email = "backfill@example.com"; uri = "email://backfill"; provider = EmailProvider.GENERIC_IMAP
            imapHost = "localhost"; imapPort = 3143; useSsl = false; enabled = true; version = 1L
        })
        fun save(mid: String, irt: String?) = emailMessageRepository.save(
            com.oconeco.spring_search_tempo.base.domain.EmailMessage().apply {
                messageId = mid; inReplyTo = irt; subject = "s"; uri = "email://backfill/$mid"
                emailAccount = account; version = 0L
            })
        save("<a@b.example>", null); save("<b@b.example>", "<a@b.example>"); save("<c@b.example>", "<b@b.example>")

        assertThat(emailMessageService.backfillThreadIds(2)).isEqualTo(3)
        assertThat(emailMessageRepository.findAll().map { it.threadId }.toSet()).containsExactly("<a@b.example>")
        assertThat(emailMessageService.backfillThreadIds(2)).isZero()
    }
}
