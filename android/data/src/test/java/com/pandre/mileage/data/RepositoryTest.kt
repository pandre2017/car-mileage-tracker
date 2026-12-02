package com.pandre.mileage.data

import com.pandre.mileage.domain.MileageException
import com.pandre.mileage.domain.MileageProblem
import com.pandre.mileage.domain.NewFuelEntry
import com.pandre.mileage.domain.SyncStatus
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response

class RepositoryTest {
    private val session =
        object : AuthSession {
            override val uid = "driver"

            override suspend fun authorization() = "Bearer fixture"
        }

    @Test
    fun rejectedEditCanBeCorrectedAndMissingRemoteIsNeverRecreated() = runTest {
        val dao = FakeDao()
        val api = FakeApi()
        val repository = DefaultMileageRepository(dao, api, session)
        repository.refresh("a")
        repository.edit("remote", NewFuelEntry("a", "2026-11-02", 1400, 4000, 7000))
        api.updateFailure =
            HttpException(
                Response.error<FuelDto>(409, """{"message":"Odometer conflict"}""".toResponseBody())
            )
        assertFalse(repository.sync())
        assertEquals("FAILED", dao.entry("remote")?.state)
        assertEquals("Odometer conflict", dao.entry("remote")?.error)
        repository.edit("remote", NewFuelEntry("a", "2026-11-02", 1500, 4000, 7000))
        assertEquals("PENDING", dao.entry("remote")?.state)
        assertEquals(null, dao.entry("remote")?.error)
        api.updateFailure = HttpException(Response.error<FuelDto>(404, "{}".toResponseBody()))
        assertFalse(repository.sync())
        assertEquals("FAILED", dao.entry("remote")?.state)
        assertEquals(0, api.creates)
    }

    @Test
    fun sharedCarEditPersistsOfflineAndRefreshCannotOverwriteIt() = runTest {
        val dao = FakeDao()
        val api = FakeApi()
        val repository = DefaultMileageRepository(dao, api, session)
        repository.refresh("a")
        val remote = requireNotNull(dao.entry("remote"))
        dao.putEntries(listOf(remote.copy(createdByUid = "wife")))
        repository.edit("remote", NewFuelEntry("a", "2026-11-02", 1400, 4000, 7000))
        assertEquals("wife", dao.entry("remote")?.createdByUid)
        assertEquals("driver", dao.entry("remote")?.pendingByUid)
        api.updateFailure = IOException("offline fixture")
        assertTrue(repository.sync())
        repository.refresh("a")
        assertEquals(4000L, repository.observeEntries("a").first().single().litersHundredths)
        assertEquals(SyncStatus.PENDING, repository.observeEntries("a").first().single().status)
        api.updateFailure = null
        assertFalse(repository.sync())
        assertEquals(SyncStatus.SYNCED, repository.observeEntries("a").first().single().status)
        assertEquals(4000L, repository.observeEntries("a").first().single().litersHundredths)
        assertEquals(0, api.creates)
    }

    @Test
    fun editingUnuploadedCreateUsesSameIdAndCreatesOnlyIfMissingRemotely() = runTest {
        val dao = FakeDao()
        val api = FakeApi()
        val repository = DefaultMileageRepository(dao, api, session)
        repository.add(NewFuelEntry("a", "2026-11-01", 1200, 4237, 7520))
        val id = dao.pending().single().id
        repository.edit(id, NewFuelEntry("a", "2026-11-02", 1400, 4000, 7000))
        assertFalse(repository.sync())
        assertEquals(id, repository.observeEntries("a").first().single().id)
        assertEquals(1, api.creates)
        assertEquals(1, api.updates)
    }

    @Test
    fun editAfterLostCreateAcknowledgementUpdatesRatherThanConflicting() = runTest {
        val dao = FakeDao()
        val api = FakeApi()
        val repository = DefaultMileageRepository(dao, api, session)
        repository.add(NewFuelEntry("a", "2026-11-01", 1200, 4237, 7520))
        val row = dao.pending().single()
        api.create(
            "Bearer fixture",
            "a",
            row.id,
            FuelInput(row.fuelDate, row.odometerKm, row.litersHundredths, row.totalPriceCents),
        )
        repository.edit(row.id, NewFuelEntry("a", "2026-11-02", 1400, 4000, 7000))
        assertFalse(repository.sync())
        assertEquals(1, api.creates)
        assertEquals(1, api.updates)
        assertEquals(4000L, repository.observeEntries("a").first().single().litersHundredths)
    }

    @Test
    fun editingOwnDateIsAllowedButAnotherRecordDateIsRejected() = runTest {
        val dao = FakeDao()
        val repository = DefaultMileageRepository(dao, FakeApi(), session)
        repository.refresh("a")
        repository.edit("remote", NewFuelEntry("a", "2026-11-01", 1200, 4000, 7000))
        repository.add(NewFuelEntry("a", "2026-11-02", 1400, 4237, 7520))
        try {
            repository.edit("remote", NewFuelEntry("a", "2026-11-02", 1300, 4000, 7000))
            fail("Expected duplicate date rejection")
        } catch (expected: IllegalArgumentException) {}
        assertEquals("2026-11-01", dao.entry("remote")?.fuelDate)
    }

    @Test
    fun dtoAndEntityMappingStayInsideDataBoundary() = runTest {
        val dao = FakeDao()
        val repository = DefaultMileageRepository(dao, FakeApi(), session)
        repository.loadCars()
        repository.refresh("a")
        assertEquals("Car A", repository.observeCars().first().single().displayName)
        assertEquals(650L, repository.observeCars().first().single().estimatedFullTankRangeKm)
        val entry = repository.observeEntries("a").first().single()
        assertEquals(SyncStatus.SYNCED, entry.status)
        assertEquals(4237L, entry.litersHundredths)
        assertEquals("a", entry.carId)
    }

    @Test
    fun retryableUploadKeepsPendingRecordAndReturnsRetry() = runTest {
        val dao = FakeDao()
        val api = FakeApi().apply { uploadFailure = IOException("offline fixture") }
        val repository = DefaultMileageRepository(dao, api, session)
        repository.add(NewFuelEntry("a", "2026-11-01", 1200, 4237, 7520))
        assertTrue(repository.sync())
        assertEquals("PENDING", dao.pending().single().state)
        api.uploadFailure = null
        assertFalse(repository.sync())
        assertTrue(dao.pending().isEmpty())
        assertEquals(1, repository.observeEntries("a").first().size)
    }

    @Test
    fun duplicateLocalDateIsRejectedWithoutOverwriting() = runTest {
        val dao = FakeDao()
        val repository = DefaultMileageRepository(dao, FakeApi(), session)
        val input = NewFuelEntry("a", "2026-11-01", 1200, 4237, 7520)
        repository.add(input)
        try {
            repository.add(input)
            fail("Expected duplicate rejection")
        } catch (expected: IllegalArgumentException) {
            /* expected */
        }
        assertEquals(1, dao.pending().size)
    }

    @Test
    fun networkFailureMapsToDomainAndCancellationPropagates() = runTest {
        val api = FakeApi().apply { profileFailure = IOException("offline fixture") }
        val repository = DefaultMileageRepository(FakeDao(), api, session)
        try {
            repository.loadCars()
            fail("Expected failure")
        } catch (error: MileageException) {
            assertEquals(MileageProblem.CONNECTION, error.problem)
        }
        assertEquals(0, api.carRequests)
        api.profileFailure = CancellationException("cancel fixture")
        try {
            repository.loadCars()
            fail("Expected cancellation")
        } catch (expected: CancellationException) {
            /* expected */
        }
        assertEquals(0, api.carRequests)
    }
}

private class FakeApi : MileageApi {
    var profileFailure: Exception? = null
    var uploadFailure: Exception? = null
    var carRequests = 0
    var creates = 0
    var updates = 0
    var updateFailure: Exception? = null
    private var entry =
        FuelDto("remote", "2026-11-01", 1200, 4237, 7520, "driver", "2026-11-01T12:00:00Z")

    override suspend fun me(auth: String): Profile {
        profileFailure?.let { throw it }
        return Profile("driver", "Driver", "fixture@example.test")
    }

    override suspend fun cars(auth: String): List<CarDto> {
        carRequests++
        return listOf(CarDto("a", "Car A", 650))
    }

    override suspend fun history(auth: String, carId: String) = listOf(entry)

    override suspend fun update(
        auth: String,
        carId: String,
        id: String,
        input: FuelInput,
    ): FuelDto {
        updates++
        updateFailure?.let { throw it }
        if (id != entry.id) throw HttpException(Response.error<FuelDto>(404, "{}".toResponseBody()))
        entry =
            entry.copy(
                fuelDate = input.fuelDate,
                odometerKm = input.odometerKm,
                litersHundredths = input.litersHundredths,
                totalPriceCents = input.totalPriceCents,
            )
        return entry
    }

    override suspend fun create(
        auth: String,
        carId: String,
        id: String,
        input: FuelInput,
    ): FuelDto {
        creates++
        uploadFailure?.let { throw it }
        entry =
            entry.copy(
                id = id,
                fuelDate = input.fuelDate,
                odometerKm = input.odometerKm,
                litersHundredths = input.litersHundredths,
                totalPriceCents = input.totalPriceCents,
            )
        return entry
    }
}

private class FakeDao : MileageDao {
    private val storedCars = MutableStateFlow(emptyList<CarEntity>())
    private val storedEntries = MutableStateFlow(emptyList<EntryEntity>())
    private val refreshes = MutableStateFlow(emptyList<RefreshEntity>())

    override fun cars() = storedCars

    override fun entries(carId: String) = storedEntries.map {
        it.filter { entry -> entry.carId == carId }
    }

    override suspend fun entry(id: String) = storedEntries.value.firstOrNull { it.id == id }

    override suspend fun unsynced(carId: String) =
        storedEntries.value.filter { it.carId == carId && it.state != "SYNCED" }

    override suspend fun pending() = storedEntries.value.filter { it.state == "PENDING" }

    override suspend fun onDate(carId: String, date: String) =
        storedEntries.value.firstOrNull { it.carId == carId && it.fuelDate == date }

    override fun refreshed(carId: String) = refreshes.map {
        it.firstOrNull { refresh -> refresh.carId == carId }
    }

    override suspend fun putCars(cars: List<CarEntity>) {
        storedCars.value = cars
    }

    override suspend fun clearCars() {
        storedCars.value = emptyList()
    }

    override suspend fun putEntries(entries: List<EntryEntity>) {
        storedEntries.value =
            storedEntries.value.filter { old -> entries.none { it.id == old.id } } + entries
    }

    override suspend fun putRefresh(refresh: RefreshEntity) {
        refreshes.value = refreshes.value.filter { it.carId != refresh.carId } + refresh
    }

    override suspend fun clearSynced(carId: String) {
        storedEntries.value =
            storedEntries.value.filterNot { it.carId == carId && it.state == "SYNCED" }
    }

    override suspend fun status(id: String, state: String, error: String?) {
        storedEntries.value =
            storedEntries.value.map {
                if (it.id == id) it.copy(state = state, error = error) else it
            }
    }
}
