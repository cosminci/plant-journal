import { expect, it } from "vitest";
import * as Journal from "../../src/domain/Journal";
import { isAttentionProjectionValid } from "../../src/usecases/AttentionProjection";

it.each([
  { plants: ["fern", "monstera"], recentlyArchived: ["monstera"], expected: true },
  { plants: ["fern", "fern"], recentlyArchived: [], expected: false },
  { plants: ["monstera"], recentlyArchived: [], expected: false },
])("should accept only unique active or recently archived plants", (row) => {
  const watering = {
    kind: "unavailable",
    sampleCount: Journal.parseNonNegativeInt(0),
    maybeElapsed: null,
  } as const;
  const plants = row.plants.map((plant) => ({ plant: Journal.parsePlantId(plant), watering }));
  const projection = { measuredAt: Journal.parseInstant("2026-03-01T00:00:00Z"), plants };
  const archived = new Set(row.recentlyArchived.map(Journal.parsePlantId));

  const valid = isAttentionProjectionValid(
    projection,
    new Set([Journal.parsePlantId("fern")]),
    archived,
  );

  expect(valid).toBe(row.expected);
});
