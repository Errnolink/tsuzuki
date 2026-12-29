package tachiyomi.data

import androidx.paging.PagingSource
import app.cash.sqldelight.ExecutableQuery
import app.cash.sqldelight.Query
import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import app.cash.sqldelight.coroutines.mapToOne
import app.cash.sqldelight.coroutines.mapToOneOrNull
import app.cash.sqldelight.db.SqlDriver
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.transform

class AndroidDatabaseHandler(
    val db: Database,
    private val driver: SqlDriver,
    val queryDispatcher: CoroutineDispatcher = Dispatchers.IO,
    // KMK -->
    // A transaction blocks a thread of this dispatcher until its caller, resumed on the caller's own
    // dispatcher (usually Dispatchers.IO), has run it. Sharing Dispatchers.IO let a burst of 64 or more
    // transactions (a global search over many sources) block every IO thread, so no caller could resume
    // and all IO work in the app hung. A view of Dispatchers.IO gets its own thread budget. So this must never
    // share a thread limit with queryDispatcher: a handler given its own queryDispatcher must pass one too.
    val transactionDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(64),
    // KMK <--
    private val repaired: DatabaseReady? = null,
) : DatabaseHandler {

    val suspendingTransactionId = ThreadLocal<Int>()

    private val holds = MutableStateFlow(0)
    private val paces = MutableStateFlow(0)

    override suspend fun <T> holdingSubscriptions(block: suspend () -> T): T {
        holds.update { it + 1 }
        try {
            return block()
        } finally {
            holds.update { it - 1 }
        }
    }

    override suspend fun <T> pacingSubscriptions(block: suspend () -> T): T {
        paces.update { it + 1 }
        try {
            return block()
        } finally {
            paces.update { it - 1 }
        }
    }

    private fun <T : Any> Query<T>.changes(): Flow<Query<T>> = flow {
        repaired?.awaitRepaired()
        var delivered = false
        emitAll(
            asFlow()
                .combine(holds.map { it > 0 }.distinctUntilChanged()) { query, held ->
                    query.takeIf { !held || !delivered }?.also { delivered = true }
                }
                .filterNotNull(),
        )
    }
        // Paced: emit a change at once, then hold the pipeline for the window; changes in between
        // collapse into the latest one.
        .conflate()
        .transform { query ->
            emit(query)
            if (paces.value > 0) delay(SUBSCRIPTION_PACE_MILLIS)
        }

    override suspend fun <T> await(inTransaction: Boolean, block: suspend Database.() -> T): T {
        return dispatch(inTransaction, block)
    }

    override suspend fun <T : Any> awaitList(
        inTransaction: Boolean,
        block: suspend Database.() -> Query<T>,
    ): List<T> {
        return dispatch(inTransaction) { block(db).executeAsList() }
    }

    // SY -->
    override suspend fun <T : Any> awaitListExecutable(
        inTransaction: Boolean,
        block: suspend Database.() -> ExecutableQuery<T>,
    ): List<T> {
        return dispatch(inTransaction) { block(db).executeAsList() }
    }
    // SY <--

    override suspend fun <T : Any> awaitOne(
        inTransaction: Boolean,
        block: suspend Database.() -> Query<T>,
    ): T {
        return dispatch(inTransaction) { block(db).executeAsOne() }
    }

    override suspend fun <T : Any> awaitOneExecutable(
        inTransaction: Boolean,
        block: suspend Database.() -> ExecutableQuery<T>,
    ): T {
        return dispatch(inTransaction) { block(db).executeAsOne() }
    }

    override suspend fun <T : Any> awaitOneOrNull(
        inTransaction: Boolean,
        block: suspend Database.() -> Query<T>,
    ): T? {
        return dispatch(inTransaction) { block(db).executeAsOneOrNull() }
    }

    override suspend fun <T : Any> awaitOneOrNullExecutable(
        inTransaction: Boolean,
        block: suspend Database.() -> ExecutableQuery<T>,
    ): T? {
        return dispatch(inTransaction) { block(db).executeAsOneOrNull() }
    }

    override fun <T : Any> subscribeToList(
        debounceMillis: Long,
        block: Database.() -> Query<T>,
    ): Flow<List<T>> {
        val queries = block(db).changes()
        if (debounceMillis == 0L) return queries.mapToList(queryDispatcher)
        return flow {
            var first = true
            emitAll(
                queries.conflate().debounce {
                    if (first) {
                        first = false
                        0L
                    } else {
                        debounceMillis
                    }
                }.mapToList(queryDispatcher),
            )
        }
    }

    override fun <T : Any> subscribeToOne(block: Database.() -> Query<T>): Flow<T> {
        return block(db).changes().mapToOne(queryDispatcher)
    }

    override fun <T : Any> subscribeToOneOrNull(block: Database.() -> Query<T>): Flow<T?> {
        return block(db).changes().mapToOneOrNull(queryDispatcher)
    }

    override fun <T : Any> subscribeToPagingSource(
        countQuery: Database.() -> Query<Long>,
        queryProvider: Database.(Long, Long) -> Query<T>,
    ): PagingSource<Long, T> {
        return QueryPagingSource(
            handler = this,
            countQuery = countQuery,
            queryProvider = { limit, offset ->
                queryProvider.invoke(db, limit, offset)
            },
        )
    }

    private suspend fun <T> dispatch(inTransaction: Boolean, block: suspend Database.() -> T): T {
        repaired?.awaitRepaired()
        // Create a transaction if needed and run the calling block inside it.
        if (inTransaction) {
            return withTransaction { block(db) }
        }

        // If we're currently in the transaction thread, there's no need to dispatch our query.
        if (driver.currentTransaction() != null) {
            return block(db)
        }

        // Get the current database context and run the calling block.
        val context = getCurrentDatabaseContext()
        return withContext(context) { block(db) }
    }
}

private const val SUBSCRIPTION_PACE_MILLIS = 2_000L
