package com.pandre.mileage.domain.usecase

import com.pandre.mileage.domain.MileageRepository
import com.pandre.mileage.domain.NewFuelEntry
import com.pandre.mileage.domain.SyncScheduler

class EditFuelEntryUseCase(
    private val repository: MileageRepository,
    private val scheduler: SyncScheduler,
) {
    suspend operator fun invoke(entryId: String, entry: NewFuelEntry) {
        require(entryId.isNotBlank()) { "Select a fueling." }
        require(entry.carId.isNotBlank()) { "Select a car." }
        entry.validate()
        repository.edit(entryId, entry)
        scheduler.schedule()
    }
}
