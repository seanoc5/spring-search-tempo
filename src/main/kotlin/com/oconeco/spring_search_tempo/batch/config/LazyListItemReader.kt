package com.oconeco.spring_search_tempo.batch.config

import org.springframework.batch.item.ItemReader


/**
 * Reads a list that is loaded on the first `read()` rather than at job-build time,
 * so a browser DB copy happens when the step runs and is released before writing.
 */
class LazyListItemReader<T : Any>(private val loader: () -> List<T>) : ItemReader<T> {

    private var iterator: Iterator<T>? = null

    override fun read(): T? {
        val it = iterator ?: loader().iterator().also { iterator = it }
        return if (it.hasNext()) it.next() else null
    }

}
