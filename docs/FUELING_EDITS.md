# Editing fuelings

Tap any fueling card, in either the five-recent list or the full grouped history, to open the existing form in edit mode. Date, odometer, liters, and total price are prefilled. The price per liter is recalculated from liters and price. Cancel discards form changes. Save validates the input, updates the same local record, closes the form, and schedules synchronization. Records, ordering, month grouping, and estimates update from the local database streams.

## Offline behavior

Edits keep the existing record ID and original creator. The pending-write actor is stored separately so either shared-car member can edit a server-backed record. New local records remain editable before their first successful upload. Re-editing a rejected proposal clears its error and queues the corrected values.

- A new, unchanged local record uses the existing idempotent create PUT.
- An edit to a known server record uses PATCH.
- An edit to a not-yet-acknowledged local create first tries PATCH. If the record does not exist, it uses PUT with the same ID. This also handles a create that reached the server but whose response was lost.
- Refresh preserves pending and rejected local values with matching IDs instead of replacing them with older server values.
- Network failures and retryable server errors keep changes pending. Permanent rejections appear on the card; tap it to correct and save again. Authentication failures require sign-in recovery.

The app checks date collisions locally, excluding the edited record itself. The backend additionally checks that the new date and odometer fit between other records. A server rejection retains the local proposal as a failed entry; it does not silently revert or delete it. As before, failed entries do not contribute to estimates.

## Backend

`PATCH /v1/cars/{carId}/fuel-entries/{entryId}` requires a Firebase bearer token, an enabled user, and car membership. Either shared-car member may edit; ownership of the original record is not required. The request supplies all four mutable fields using the existing integer units. There is no delete or partial-field-edit API.

The backend preserves `id`, `createdAt`, and `createdByUid`, adds `updatedAt`/`updatedByUid`, and validates other entries in a Firestore transaction. Identical retries leave audit metadata unchanged. Valid concurrent edits use last-write-wins; there is no version-conflict dialog in this personal-use scope. Backup and restore preserve optional edit audit metadata and accept older records without it.

## Upgrade and rollout

Deploy the updated backend before distributing the new APK, so PATCH is available. Existing create requests from older APKs continue to work. Firestore records need no manual migration.

Room upgrades from version 2 to 3 by adding pending-write operation and actor columns. Migration 1 → 2 → 3 is supported. Existing cars, records, states, errors, and refresh timestamps are retained. Do not clear app data or uninstall to upgrade, as that would remove unsynced local data.

## Architecture and tests

`EditFuelEntryUseCase` in `:domain` validates input, calls the repository contract, and schedules sync after a successful local write. The ViewModel receives it through constructor injection; Compose renders the form and forwards actions. Room, Retrofit, and retry policy stay in `:data`.

Tests cover exact prefilled fields, cancellation, save identity, editing from both lists, local persistence, shared-car authorship, pending-create edits, lost-response recovery, duplicate dates, PATCH wire format, Room migration, backend membership, date/odometer validation, audit metadata, and retry idempotency. Screen fixtures and local emulators do not verify a live Cloud Run deployment.
