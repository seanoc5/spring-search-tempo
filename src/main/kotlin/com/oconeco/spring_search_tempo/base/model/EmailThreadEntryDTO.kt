package com.oconeco.spring_search_tempo.base.model

import java.time.OffsetDateTime

/** One row of the thread panel on the email detail page (issue #207). */
data class EmailThreadEntryDTO(
    val id: Long,
    val sentDate: OffsetDateTime?,
    val fromAddress: String?,
    val subject: String?
)
