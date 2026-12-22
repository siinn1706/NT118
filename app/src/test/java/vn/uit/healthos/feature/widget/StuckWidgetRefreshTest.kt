package vn.uit.healthos.feature.widget

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.uit.healthos.feature.home.HomeUiState
import vn.uit.healthos.feature.home.collectWithFollowUp
import vn.uit.healthos.feature.hydration.HydrationDao
import vn.uit.healthos.feature.hydration.HydrationLogEntity
import vn.uit.healthos.feature.hydration.HydrationRepository
import vn.uit.healthos.feature.hydration.DailyHydrationTotal
import vn.uit.healthos.feature.steps.MetricIngestPayload

/** Glance waits for WorkManager without a limit of its own; nothing the user sees or saves may wait with it. */
@OptIn(ExperimentalCoroutinesApi::class)
class StuckWidgetRefreshTest {

    private val stuckUpdater = WidgetUpdater(render = { awaitCancellation() }, enqueuePeriodicRefresh = {})

    private class FakeHydrationDao : HydrationDao {
        val rows = MutableStateFlow<List<HydrationLogEntity>>(emptyList())
        override fun observeTotalForDate(date: String): Flow<Int> = flowOf(0)
        override suspend fun totalForDate(date: String) = rows.value.filter { it.date == date }.sumOf { it.amountMl }
        override suspend fun dailyTotalsInRange(fromDate: String, toDate: String) = emptyList<DailyHydrationTotal>()
        override fun observeLastLoggedAtForDate(date: String): Flow<Long?> = flowOf(null)
        override suspend fun insert(entry: HydrationLogEntity) = rows.update { it + entry }
        override suspend fun lastLoggedAt(): Long? = rows.value.maxOfOrNull { it.loggedAtMs }
    }

    @Test
    fun `Home keeps showing new numbers while a widget refresh is stuck`() = runTest {
        val sources = MutableStateFlow(HomeUiState(stepsToday = 0))
        val shown = MutableStateFlow(HomeUiState())
        backgroundScope.launch {
            sources.collectWithFollowUp(
                followUp = { stuckUpdater.update(WidgetKind.HYDRATION_DEPENDENT) },
            ) { shown.value = it }
        }
        runCurrent()

        sources.value = HomeUiState(stepsToday = 7_405, hydrationMl = 1_650)
        runCurrent()

        assertEquals(7_405, shown.value.stepsToday)
        assertEquals(1_650, shown.value.hydrationMl)
    }

    @Test
    fun `the follow-up runs one at a time and catches up with the latest value`() = runTest {
        val sources = MutableStateFlow(1)
        val gate = CompletableDeferred<Unit>()
        val followedUp = mutableListOf<Int>()
        backgroundScope.launch {
            sources.collectWithFollowUp(
                followUp = {
                    followedUp += it
                    gate.await()
                },
            ) { }
        }
        runCurrent()
        sources.value = 2
        runCurrent()
        sources.value = 3
        runCurrent()
        assertEquals(listOf(1), followedUp)

        gate.complete(Unit)
        runCurrent()

        assertEquals(listOf(1, 3), followedUp)
    }

    @Test
    fun `adding water saves, queues and returns while a widget refresh is stuck`() = runTest {
        val dao = FakeHydrationDao()
        val queued = mutableListOf<MetricIngestPayload>()
        var afterWidgets = false
        val repository = HydrationRepository(
            dao = dao,
            enqueueHydration = { queued += it },
            runInTransaction = { block -> block() },
            observeBaselineFor = { flowOf(0) },
            onWaterAdded = { _, _ ->
                stuckUpdater.update(WidgetKind.HYDRATION_DEPENDENT)
                afterWidgets = true
            },
        )

        val adding = backgroundScope.launch { repository.addWater(250) }
        advanceTimeBy(10_000)

        assertTrue("addWater must return", adding.isCompleted)
        assertTrue("the coach and Health Connect steps after the widgets still run", afterWidgets)
        assertEquals(listOf(250), dao.rows.value.map { it.amountMl })
        assertEquals(1, queued.size)
    }

    @Test
    fun `every requested widget is still rendered when nothing is stuck`() = runTest {
        val rendered = mutableListOf<WidgetKind>()
        WidgetUpdater(render = { rendered += it }, enqueuePeriodicRefresh = {}).updateAll()

        assertEquals(WidgetKind.entries.toList(), rendered)
    }
}
