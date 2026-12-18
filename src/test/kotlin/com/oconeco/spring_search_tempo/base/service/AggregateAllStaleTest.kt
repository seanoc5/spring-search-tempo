package com.oconeco.spring_search_tempo.base.service

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

/** Unit test: the stale-file walk must not issue an extra empty query after a short page (#218). */
class AggregateAllStaleTest {

    private val service = mock(FileEmbeddingService::class.java)

    @Test
    fun `a single short page costs exactly one query`() {
        `when`(service.aggregateStalePage(0L, 200)).thenReturn(StalePage(7L, listOf(5L, 7L), 3))

        val total = service.aggregateAllStale(200)

        assertThat(total).isEqualTo(2L)
        verify(service, times(1)).aggregateStalePage(0L, 200)
    }

    @Test
    fun `a full page is followed by one more query and an empty page ends the walk`() {
        `when`(service.aggregateStalePage(0L, 2)).thenReturn(StalePage(2L, listOf(1L, 2L), 2))
        `when`(service.aggregateStalePage(2L, 2)).thenReturn(StalePage(null, emptyList(), 0))

        val total = service.aggregateAllStale(2)

        assertThat(total).isEqualTo(2L)
        verify(service, times(1)).aggregateStalePage(0L, 2)
        verify(service, times(1)).aggregateStalePage(2L, 2)
    }
}
