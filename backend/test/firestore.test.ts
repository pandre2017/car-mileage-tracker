import { test } from "node:test";
import assert from "node:assert/strict";
import { initializeApp } from "firebase-admin/app";
import { getFirestore } from "firebase-admin/firestore";
import { FirestoreStore } from "../src/firestore.js";
import { randomUUID } from "node:crypto";

test(
  "Firestore enforces membership, idempotency, chronology and concurrent dates",
  { skip: !process.env.FIRESTORE_EMULATOR_HOST },
  async () => {
    initializeApp({ projectId: "demo-car-mileage" });
    const db = getFirestore();
    const store = new FirestoreStore(db);
    const uid = `test-${randomUUID()}`;
    const carId = `test-${randomUUID()}`;
    const spouse = `test-${randomUUID()}`;
    await db.doc(`users/${uid}`).set({ enabled: true });
    await db
      .doc(`cars/${carId}`)
      .set({ memberUids: [uid], displayName: "Test", revision: 0 });
    const input = {
      fuelDate: "2026-11-03",
      odometerKm: 1400,
      litersHundredths: 4237,
      totalPriceCents: 7520,
    };
    const id = randomUUID();
    try {
      assert.equal(
        (await store.cars(uid)).find((car) => car.id === carId)
          ?.estimatedFullTankRangeKm,
        null,
      );
      await db.doc(`cars/${carId}`).update({ estimatedFullTankRangeKm: 650 });
      assert.equal(
        (await store.cars(uid)).find((car) => car.id === carId)
          ?.estimatedFullTankRangeKm,
        650,
      );
      await assert.rejects(store.history("stranger", carId));
      assert.equal((await store.create(uid, carId, id, input)).created, true);
      assert.equal((await store.create(uid, carId, id, input)).created, false);
      await assert.rejects(
        store.create(uid, carId, id, { ...input, totalPriceCents: 1 }),
      );
      await store.create(uid, carId, randomUUID(), {
        ...input,
        fuelDate: "2026-11-01",
        odometerKm: 1000,
      });
      const results = await Promise.allSettled(
        [1200, 1250].map((odometerKm) =>
          store.create(uid, carId, randomUUID(), {
            ...input,
            fuelDate: "2026-11-02",
            odometerKm,
          }),
        ),
      );
      assert.equal(
        results.filter((value) => value.status === "fulfilled").length,
        1,
      );
      assert.equal((await store.history(uid, carId)).length, 3);
      await db.doc(`users/${spouse}`).set({ enabled: true });
      await db.doc(`cars/${carId}`).update({ memberUids: [uid, spouse] });
      const changed = { ...input, odometerKm: 1600, litersHundredths: 4000 };
      const edited = await store.update(spouse, carId, id, changed);
      assert.equal(edited.id, id);
      assert.equal(edited.createdByUid, uid);
      assert.equal(edited.updatedByUid, spouse);
      assert.deepEqual(await store.update(spouse, carId, id, changed), edited);
      assert.equal((await store.history(uid, carId)).length, 3);
      await assert.rejects(
        store.update(uid, carId, id, { ...changed, fuelDate: "2026-11-02" }),
        { code: "DATE_EXISTS" },
      );
      await assert.rejects(
        store.update(uid, carId, id, { ...changed, odometerKm: 1000 }),
        { code: "ODOMETER_CONFLICT" },
      );
      const moved = await store.update(uid, carId, id, {
        ...changed,
        fuelDate: "2026-11-04",
        odometerKm: 1800,
      });
      assert.equal(moved.fuelDate, "2026-11-04");
      assert.equal(moved.createdAt, edited.createdAt);
      await assert.rejects(store.update(uid, carId, randomUUID(), changed), {
        code: "ENTRY_NOT_FOUND",
      });
      await assert.rejects(store.update("stranger", carId, id, changed));
      await db.doc(`users/${uid}`).update({ enabled: false });
      await assert.rejects(store.create(uid, carId, id, input));
      await assert.rejects(store.update(uid, carId, id, input));
    } finally {
      await db.recursiveDelete(db.doc(`cars/${carId}`));
      await db.doc(`users/${uid}`).delete();
      await db.doc(`users/${spouse}`).delete();
      await db.terminate();
    }
  },
);
