import { describe, expect, it } from "vitest";
import { orderPlantAttention } from "../../src/app/PlantAttentionOrdering";
import * as Journal from "../../src/domain/Journal";

describe("plant attention ordering", () => {
  const referencePlant: Journal.Plant = {
    id: Journal.parsePlantId("plant"),
    registeredAt: Journal.parseInstant("2026-02-01T00:00:00Z"),
    details: {
      species: Journal.parseSpecies("Ficus"),
      maybeNickname: null,
      location: Journal.parseLocation("Office"),
      substrate: Journal.makeSubstrate([
        {
          component: Journal.parseSubstrateComponentId("00000000-0000-4000-8000-000000000003"),
          share: Journal.parsePercentage(100),
        },
      ]),
      status: "active",
    },
  };

  it("should place plants without a watering deadline before plants with one", () => {
    const unknownPlant = { ...referencePlant, id: Journal.parsePlantId("unknown") };
    const scoredPlant = { ...referencePlant, id: Journal.parsePlantId("scored") };
    const unknown: Journal.PlantAttention = {
      plant: unknownPlant,
      watering: {
        kind: "unavailable",
        sampleCount: Journal.parseNonNegativeInt(4),
        maybeElapsed: null,
      },
    };
    const scored: Journal.PlantAttention = {
      plant: scoredPlant,
      watering: {
        kind: "current",
        sampleCount: Journal.parseNonNegativeInt(5),
        averageInterval: Journal.parseMilliseconds("172800000"),
        elapsed: Journal.parseMilliseconds("86400000"),
      },
    };

    const orderedPlantIds = orderPlantAttention([scored, unknown]).map(({ plant }) => plant.id);

    expect(orderedPlantIds).toEqual(["unknown", "scored"]);
  });

  it("should order by time remaining regardless of cadence or attention category", () => {
    const lessUrgentPlant = { ...referencePlant, id: Journal.parsePlantId("less-urgent") };
    const moreUrgentPlant = { ...referencePlant, id: Journal.parsePlantId("more-urgent") };
    const overduePlant = { ...referencePlant, id: Journal.parsePlantId("overdue") };
    const lessUrgent: Journal.PlantAttention = {
      plant: lessUrgentPlant,
      watering: {
        kind: "current",
        sampleCount: Journal.parseNonNegativeInt(5),
        averageInterval: Journal.parseMilliseconds("864000000"),
        elapsed: Journal.parseMilliseconds("604800000"),
      },
    };
    const moreUrgent: Journal.PlantAttention = {
      plant: moreUrgentPlant,
      watering: {
        kind: "current",
        sampleCount: Journal.parseNonNegativeInt(5),
        averageInterval: Journal.parseMilliseconds("172800000"),
        elapsed: Journal.parseMilliseconds("86400000"),
      },
    };
    const overdue: Journal.PlantAttention = {
      plant: overduePlant,
      watering: {
        kind: "redAlert",
        sampleCount: Journal.parseNonNegativeInt(5),
        averageInterval: Journal.parseMilliseconds("86400000"),
        elapsed: Journal.parseMilliseconds("259200000"),
      },
    };

    const orderedPlantIds = orderPlantAttention([lessUrgent, moreUrgent, overdue]).map(
      ({ plant }) => plant.id,
    );

    expect(orderedPlantIds).toEqual(["overdue", "more-urgent", "less-urgent"]);
  });

  it("should place a plant with elapsed time and no average interval above recently watered plants", () => {
    const elapsedPlant = { ...referencePlant, id: Journal.parsePlantId("elapsed") };
    const recentlyWateredPlant = {
      ...referencePlant,
      id: Journal.parsePlantId("recently-watered"),
    };
    const elapsed: Journal.PlantAttention = {
      plant: elapsedPlant,
      watering: {
        kind: "overdue",
        sampleCount: Journal.parseNonNegativeInt(5),
        averageInterval: Journal.parseMilliseconds("0"),
        elapsed: Journal.parseMilliseconds("1"),
      },
    };
    const recentlyWatered: Journal.PlantAttention = {
      plant: recentlyWateredPlant,
      watering: {
        kind: "current",
        sampleCount: Journal.parseNonNegativeInt(5),
        averageInterval: Journal.parseMilliseconds("0"),
        elapsed: Journal.parseMilliseconds("0"),
      },
    };

    const orderedPlantIds = orderPlantAttention([recentlyWatered, elapsed]).map(
      ({ plant }) => plant.id,
    );

    expect(orderedPlantIds).toEqual(["elapsed", "recently-watered"]);
  });

  it("should preserve input order when plants have the same watering deadline", () => {
    const firstPlant = { ...referencePlant, id: Journal.parsePlantId("first") };
    const secondPlant = { ...referencePlant, id: Journal.parsePlantId("second") };
    const first: Journal.PlantAttention = {
      plant: firstPlant,
      watering: {
        kind: "overdue",
        sampleCount: Journal.parseNonNegativeInt(5),
        averageInterval: Journal.parseMilliseconds("2"),
        elapsed: Journal.parseMilliseconds("3"),
      },
    };
    const second: Journal.PlantAttention = {
      plant: secondPlant,
      watering: {
        kind: "overdue",
        sampleCount: Journal.parseNonNegativeInt(5),
        averageInterval: Journal.parseMilliseconds("4"),
        elapsed: Journal.parseMilliseconds("6"),
      },
    };

    const orderedPlantIds = orderPlantAttention([second, first]).map(({ plant }) => plant.id);

    expect(orderedPlantIds).toEqual(["second", "first"]);
  });

  it("should order all four watering kinds: unavailable first, then scored plants by urgency", () => {
    const unavailablePlant = { ...referencePlant, id: Journal.parsePlantId("unavailable") };
    const currentPlant = { ...referencePlant, id: Journal.parsePlantId("current") };
    const overduePlant = { ...referencePlant, id: Journal.parsePlantId("overdue") };
    const redAlertPlant = { ...referencePlant, id: Journal.parsePlantId("red-alert") };
    const unavailable: Journal.PlantAttention = {
      plant: unavailablePlant,
      watering: {
        kind: "unavailable",
        sampleCount: Journal.parseNonNegativeInt(0),
        maybeElapsed: null,
      },
    };
    const current: Journal.PlantAttention = {
      plant: currentPlant,
      watering: {
        kind: "current",
        sampleCount: Journal.parseNonNegativeInt(5),
        averageInterval: Journal.parseMilliseconds("86400000"),
        elapsed: Journal.parseMilliseconds("43200000"),
      },
    };
    const overdue: Journal.PlantAttention = {
      plant: overduePlant,
      watering: {
        kind: "overdue",
        sampleCount: Journal.parseNonNegativeInt(5),
        averageInterval: Journal.parseMilliseconds("86400000"),
        elapsed: Journal.parseMilliseconds("90000000"),
      },
    };
    const redAlert: Journal.PlantAttention = {
      plant: redAlertPlant,
      watering: {
        kind: "redAlert",
        sampleCount: Journal.parseNonNegativeInt(5),
        averageInterval: Journal.parseMilliseconds("86400000"),
        elapsed: Journal.parseMilliseconds("172800000"),
      },
    };

    const orderedIds = orderPlantAttention([current, redAlert, unavailable, overdue]).map(
      ({ plant }) => plant.id,
    );

    expect(orderedIds).toEqual(["unavailable", "red-alert", "overdue", "current"]);
  });

  it("should preserve input order for plants without a watering deadline", () => {
    const watering: Journal.WateringAttention = {
      kind: "unavailable",
      sampleCount: Journal.parseNonNegativeInt(4),
      maybeElapsed: null,
    };
    const kitchenFicus = {
      ...referencePlant,
      id: Journal.parsePlantId("kitchen-ficus"),
      registeredAt: Journal.parseInstant("2026-02-01T00:00:00Z"),
      details: { ...referencePlant.details, location: Journal.parseLocation("Kitchen") },
    };
    const officeFicus = {
      ...referencePlant,
      id: Journal.parsePlantId("office-ficus"),
      registeredAt: Journal.parseInstant("2026-02-01T00:00:00Z"),
      details: { ...referencePlant.details, location: Journal.parseLocation("Office") },
    };
    const officeMonstera = {
      ...referencePlant,
      id: Journal.parsePlantId("office-monstera"),
      registeredAt: Journal.parseInstant("2026-02-01T00:00:00Z"),
      details: {
        ...referencePlant.details,
        location: Journal.parseLocation("Office"),
        species: Journal.parseSpecies("Monstera"),
      },
    };
    const officeMontyA = {
      ...referencePlant,
      id: Journal.parsePlantId("office-monty-a"),
      registeredAt: Journal.parseInstant("2026-02-01T00:00:00Z"),
      details: {
        ...referencePlant.details,
        location: Journal.parseLocation("Office"),
        species: Journal.parseSpecies("Monstera"),
        maybeNickname: Journal.parseNickname("Monty"),
      },
    };
    const officeMontyZ = { ...officeMontyA, id: Journal.parsePlantId("office-monty-z") };
    const attention = [officeMontyZ, officeMontyA, officeMonstera, officeFicus, kitchenFicus].map(
      (plant) => ({ plant, watering }),
    );

    const orderedPlantIds = orderPlantAttention(attention).map(({ plant }) => plant.id);

    expect(orderedPlantIds).toEqual([
      "office-monty-z",
      "office-monty-a",
      "office-monstera",
      "office-ficus",
      "kitchen-ficus",
    ]);
  });
});
