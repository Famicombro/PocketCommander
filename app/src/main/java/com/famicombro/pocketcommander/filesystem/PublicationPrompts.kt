package com.famicombro.pocketcommander.filesystem

import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal object PublicationPrompts {
    @Volatile var journal: PublicationJournal? = null
        private set
    fun initialize(context: Context) {
        if (journal == null) journal = PublicationJournal(context.applicationContext)
    }

    enum class Kind { MOVE, DELETE_TEMP, FORGET_RECORDS, CLEANUP_FAILED }
    class Request(val kind: Kind, val count: Int, val answer: CompletableDeferred<Boolean>)
    val pending = MutableStateFlow<Request?>(null)
    private val lock = Mutex()
    suspend fun ask(kind: Kind, count: Int = 0): Boolean = lock.withLock {
        val request = Request(kind, count, CompletableDeferred())
        pending.value = request
        try { request.answer.await() } finally { pending.value = null }
    }
}
