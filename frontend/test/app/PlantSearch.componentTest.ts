import { describe, expect, it } from "vitest";
import { filterHistoriesBySearch } from "../../src/app/PlantSearch";
import type { GardenHistory } from "../../src/usecases/JournalLoader";
import * as Journal from "../../src/domain/Journal";

describe("plant search filtering", () => {
  const buildGardenHistory = (
    details: Partial<Journal.PlantDetails>,
    id: string,
  ): GardenHistory => ({
    kind: "garden",
    plant: {
      id: Journal.parsePlantId(id),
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
        ...details,
      },
    },
    page: { operations: [], hasNextPage: false },
    periods: [],
  });

  it("should show every plant for a blank or whitespace-only query", () => {
    const fern = buildGardenHistory({ species: Journal.parseSpecies("Fern") }, "fern");
    const monstera = buildGardenHistory({ species: Journal.parseSpecies("Monstera") }, "monstera");

    expect(filterHistoriesBySearch([fern, monstera], "")).toEqual([fern, monstera]);
    expect(filterHistoriesBySearch([fern, monstera], "   ")).toEqual([fern, monstera]);
  });

  it("should match a case-insensitive substring of the species, nickname, or location", () => {
    const bySpecies = buildGardenHistory(
      { species: Journal.parseSpecies("Monstera Deliciosa") },
      "species",
    );
    const byNickname = buildGardenHistory(
      { maybeNickname: Journal.parseNickname("Monty") },
      "nickname",
    );
    const byLocation = buildGardenHistory(
      { location: Journal.parseLocation("Living Room") },
      "location",
    );
    const unrelated = buildGardenHistory({ species: Journal.parseSpecies("Fern") }, "unrelated");

    const matched = filterHistoriesBySearch([bySpecies, byNickname, byLocation, unrelated], "mon");

    expect(matched.map((h) => h.plant.id)).toEqual(["species", "nickname"]);
  });

  it("should match a plant whose location contains the query", () => {
    const kitchenPlant = buildGardenHistory(
      { location: Journal.parseLocation("Kitchen") },
      "kitchen",
    );
    const officePlant = buildGardenHistory({ location: Journal.parseLocation("Office") }, "office");

    const matched = filterHistoriesBySearch([kitchenPlant, officePlant], "kitchen");

    expect(matched.map((h) => h.plant.id)).toEqual(["kitchen"]);
  });

  it("should not match a plant with no nickname against an empty field", () => {
    const noNickname = buildGardenHistory({ maybeNickname: null }, "no-nickname");

    expect(filterHistoriesBySearch([noNickname], "monty")).toEqual([]);
  });
});
