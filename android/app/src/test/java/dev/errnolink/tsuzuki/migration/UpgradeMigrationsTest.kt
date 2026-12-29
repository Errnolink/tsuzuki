package dev.errnolink.tsuzuki.migration

import dev.errnolink.tsuzuki.mangadex.PlainMangaDexUrlMigration
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import mihon.core.migration.Migration
import mihon.core.migration.MigrationContext
import mihon.core.migration.MigrationJobFactory
import mihon.core.migration.MigrationStrategyFactory
import mihon.core.migration.Migrator
import mihon.core.migration.migrations.migrations
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.PreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar

@OptIn(ExperimentalCoroutinesApi::class)
class UpgradeMigrationsTest {

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        Injekt = InjektScope(DefaultRegistrar())
        Injekt.addSingleton<PreferenceStore>(InMemoryPreferenceStore())
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
        Injekt = InjektScope(DefaultRegistrar())
    }

    private fun selectedMigrations(old: Int, new: Int): List<Migration> {
        val captured = slot<List<Migration>>()
        val jobFactory = mockk<MigrationJobFactory> {
            every { create(capture(captured)) } returns CompletableDeferred(true)
        }
        val strategy = MigrationStrategyFactory(jobFactory, {}).create(old, new)
        strategy(migrations)
        verify(exactly = 1) { jobFactory.create(any()) }
        return captured.captured
    }

    @Test
    fun `waiting for an upgrade lets the launcher process other events before showing home`() = runTest {
        val event = CompletableDeferred<Unit>()
        val migration = Migration.of(2f) {
            withTimeoutOrNull(2_000) { event.await() }
            true
        }
        Migrator.initialize(1, 2, listOf(migration)) {}
        val home = async(start = CoroutineStart.UNDISPATCHED) { Migrator.awaitAndRelease() }
        val waiting = !home.isCompleted
        event.complete(Unit)
        assertTrue(home.await())
        assertTrue(waiting, "The launch thread was blocked by the pending migration")
    }

    @Test
    fun `starting an upgrade returns to the launcher before doing work and still runs in version order`() = runTest {
        val order = mutableListOf<Int>()
        val chain = MigrationJobFactory(MigrationContext(false), this).create(
            listOf(3, 1, 2).map { version ->
                Migration.of(version.toFloat()) { order.add(version) }
            },
        )
        assertTrue(order.isEmpty(), "The launch thread ran migrations $order")
        chain.await()
        assertEquals(listOf(1, 2, 3), order)
    }

    @Test
    fun `upgrading from 71 to 72 runs only always migrations`() = runTest {
        val chosen = selectedMigrations(old = 71, new = 72)

        assertTrue(chosen.all { it.isAlways }, "Unexpected versioned migrations: ${chosen.filterNot { it.isAlways }}")
        assertTrue(chosen.any { it is PlainMangaDexUrlMigration })
    }

    @Test
    fun `upgrading from 71 to 81 runs no stale migrations between 72 and 81`() = runTest {
        val chosen = selectedMigrations(old = 71, new = 81)

        assertEquals(
            emptyList<Migration>(),
            chosen.filter { !it.isAlways && it.version.toInt() in 72..81 },
        )
        assertTrue(chosen.any { it is PlainMangaDexUrlMigration })
    }
}
