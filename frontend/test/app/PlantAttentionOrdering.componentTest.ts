import { describe, expect, it } from "vitest";
import { orderPlantAttention } from "../../src/app/PlantAttentionOrdering";
import * as Journal from "../../src/domain/Journal";

describe("plant attention ordering", () => {
  it("should order by time remaining regardless of cadence or attention category", () => {
    const lessUrgent = buildRowWithDeadline({
      id: "less-urgent",
      kind: "current",
      averageIntervalMillis: "864000000",
      elapsedMillis: "604800000",
    });
    const moreUrgent = buildRowWithDeadline({
      id: "more-urgent",
      kind: "current",
      averageIntervalMillis: "172800000",
      elapsedMillis: "86400000",
    });
    const redAlert = buildRowWithDeadline({
      id: "red-alert",
      kind: "redAlert",
      averageIntervalMillis: "86400000",
      elapsedMillis: "259200000",
    });

    expect(orderPlantAttention([lessUrgent, moreUrgent, redAlert])).toEqual([
      redAlert,
      moreUrgent,
      lessUrgent,
    ]);
  });

  it("should place unavailable watering before plants with a deadline", () => {
    const unknown = {
      id: "unknown",
      watering: {
        kind: "unavailable" as const,
        sampleCount: Journal.parseNonNegativeInt(4),
        maybeElapsed: null,
      },
    };
    const scored = buildRowWithDeadline({
      id: "scored",
      kind: "current",
      averageIntervalMillis: "172800000",
      elapsedMillis: "86400000",
    });

    expect(orderPlantAttention([scored, unknown])).toEqual([unknown, scored]);
  });

  it("should put unavailable watering first and order all scored kinds by deadline", () => {
    const unavailable = {
      id: "unavailable",
      watering: {
        kind: "unavailable" as const,
        sampleCount: Journal.parseNonNegativeInt(0),
        maybeElapsed: null,
      },
    };
    const current = buildRowWithDeadline({
      id: "current",
      kind: "current",
      averageIntervalMillis: "86400000",
      elapsedMillis: "43200000",
    });
    const overdue = buildRowWithDeadline({
      id: "overdue",
      kind: "overdue",
      averageIntervalMillis: "86400000",
      elapsedMillis: "90000000",
    });
    const redAlert = buildRowWithDeadline({
      id: "red-alert",
      kind: "redAlert",
      averageIntervalMillis: "86400000",
      elapsedMillis: "172800000",
    });

    expect(orderPlantAttention([current, redAlert, unavailable, overdue])).toEqual([
      unavailable,
      redAlert,
      overdue,
      current,
    ]);
  });

  it("should place elapsed time before zero elapsed time at zero cadence", () => {
    const elapsed = buildRowWithDeadline({
      id: "elapsed",
      kind: "overdue",
      averageIntervalMillis: "0",
      elapsedMillis: "1",
    });
    const recentlyWatered = buildRowWithDeadline({
      id: "recently-watered",
      kind: "current",
      averageIntervalMillis: "0",
      elapsedMillis: "0",
    });

    expect(orderPlantAttention([recentlyWatered, elapsed])).toEqual([elapsed, recentlyWatered]);
  });

  it("should put the earlier deadline first even when both plants are overdue", () => {
    const laterDeadline = buildRowWithDeadline({
      id: "first",
      kind: "overdue",
      averageIntervalMillis: "2",
      elapsedMillis: "3",
    });
    const earlierDeadline = buildRowWithDeadline({
      id: "second",
      kind: "overdue",
      averageIntervalMillis: "4",
      elapsedMillis: "6",
    });

    expect(orderPlantAttention([laterDeadline, earlierDeadline])).toEqual([
      earlierDeadline,
      laterDeadline,
    ]);
  });

  it("should preserve input order when watering deadlines are equal", () => {
    const b = buildRowWithDeadline({
      id: "b",
      kind: "overdue",
      averageIntervalMillis: "4",
      elapsedMillis: "5",
    });
    const a = buildRowWithDeadline({
      id: "a",
      kind: "overdue",
      averageIntervalMillis: "2",
      elapsedMillis: "3",
    });

    expect(orderPlantAttention([b, a])).toEqual([b, a]);
  });

  it("should preserve input order for plants without a watering deadline", () => {
    const watering: Journal.WateringAttention = {
      kind: "unavailable",
      sampleCount: Journal.parseNonNegativeInt(4),
      maybeElapsed: null,
    };
    const rows = [
      { id: "office-monty-z", location: "Office", species: "Monstera", maybeNickname: "Monty" },
      { id: "office-monty-a", location: "Office", species: "Monstera", maybeNickname: "Monty" },
      { id: "office-monstera", location: "Office", species: "Monstera", maybeNickname: null },
      { id: "office-ficus", location: "Office", species: "Ficus lyrata", maybeNickname: null },
      { id: "kitchen-ficus", location: "Kitchen", species: "Ficus lyrata", maybeNickname: null },
    ].map(({ id, ...details }) => ({ watering, history: { plant: { id, details } } }));

    const orderedIds = orderPlantAttention(rows).map(({ history }) => history.plant.id);

    expect(orderedIds).toEqual([
      "office-monty-z",
      "office-monty-a",
      "office-monstera",
      "office-ficus",
      "kitchen-ficus",
    ]);
  });
});

const buildRowWithDeadline = (input: {
  id: string;
  kind: Exclude<Journal.WateringAttention["kind"], "unavailable">;
  averageIntervalMillis: string;
  elapsedMillis: string;
}) => ({
  id: input.id,
  watering: {
    kind: input.kind,
    sampleCount: Journal.parseNonNegativeInt(5),
    averageInterval: Journal.parseMilliseconds(input.averageIntervalMillis),
    elapsed: Journal.parseMilliseconds(input.elapsedMillis),
  },
});
