package com.oconeco.spring_search_tempo.base.service

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import kotlin.math.sqrt

@DisplayName("EmbeddingAggregation (issue #168 v1: L2-normalized mean pooling)")
class EmbeddingAggregationTest {

    @Test
    fun `mean averages component-wise`() {
        val m = EmbeddingAggregation.mean(listOf(floatArrayOf(1f, 0f, 3f), floatArrayOf(3f, 2f, 1f)))
        assertThat(m).containsExactly(2f, 1f, 2f)
    }

    @Test
    fun `l2Normalize yields unit length and preserves direction`() {
        val n = EmbeddingAggregation.l2Normalize(floatArrayOf(3f, 4f))
        assertThat(n[0]).isCloseTo(0.6f, org.assertj.core.data.Offset.offset(1e-6f))
        assertThat(n[1]).isCloseTo(0.8f, org.assertj.core.data.Offset.offset(1e-6f))
        assertThat(sqrt(n.sumOf { it.toDouble() * it })).isCloseTo(1.0, org.assertj.core.data.Offset.offset(1e-6))
    }

    @Test
    fun `l2Normalize leaves a zero vector unchanged`() {
        assertThat(EmbeddingAggregation.l2Normalize(floatArrayOf(0f, 0f))).containsExactly(0f, 0f)
    }

    @Test
    fun `pgvector text round-trips`() {
        val v = floatArrayOf(0.5f, -1.25f, 0f)
        assertThat(EmbeddingAggregation.parsePgVector(EmbeddingAggregation.toPgVector(v))).containsExactly(*v)
    }

    @Test
    fun `mean rejects empty input and mismatched dimensions`() {
        assertThatThrownBy { EmbeddingAggregation.mean(emptyList()) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { EmbeddingAggregation.mean(listOf(floatArrayOf(1f), floatArrayOf(1f, 2f))) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }
}
