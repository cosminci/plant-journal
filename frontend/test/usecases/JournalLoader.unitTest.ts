import { describe, expect, it, vi } from "vitest";
import * as Journal from "../../src/domain/Journal";
import { createJournalLoader, type GardenHistory } from "../../src/usecases/JournalLoader";

describe("JournalLoader", () => {
  const plant: Journal.Plant = {
    id: Journal.parsePlantId("ficus"),
    registeredAt: Journal.parseInstant("2026-02-01T00:00:00Z"),
    details: {
      species: Journal.parseSpecies("Ficus lyrata"),
      maybeNickname: null,
      location: Journal.parseLocation("Balcony"),
      substrate: Journal.makeSubstrate([
        {
          component: Journal.parseSubstrateComponentId("00000000-0000-4000-8000-000000000003"),
          share: Journal.parsePercentage(100),
        },
      ]),
      status: "active",
    },
  };
  const page = { operations: [], hasNextPage: false } as const;

  it("should publish the garden and cemetery with their respective plant histories", async () => {
    const archivedPlant = { ...plant, details: { ...plant.details, status: "archived" } } as const;
    const gardenRefs: Refs = { updates: [], reads: [], histories: [] };
    const cemeteryRefs: Refs = { updates: [], reads: [], histories: [] };
    const garden = buildJournalLoader(gardenRefs, {
      plants: Promise.resolve({ kind: "read", plants: [plant] }),
    });
    const cemetery = buildJournalLoader(cemeteryRefs, {
      plants: Promise.resolve({ kind: "read", plants: [archivedPlant] }),
    });

    await garden.loadGarden((update) => {
      update();
      return Promise.resolve();
    });
    await cemetery.loadCemetery();

    expect(gardenRefs.updates).toEqual([
      { components: [], mixes: [], pesticides: [] },
      {
        kind: "garden",
        histories: [{ kind: "garden", plant, page, periods: [] }],
        archivedCount: 1,
      },
    ]);
    expect(cemeteryRefs.updates).toEqual([
      {
        kind: "cemetery",
        histories: [{ kind: "cemetery", plant: archivedPlant, page, dates: { kind: "empty" } }],
      },
    ]);
    expect(gardenRefs.reads).toEqual([{ plants: undefined }, { operations: plant.id }]);
    expect(cemeteryRefs.reads).toEqual([{ plants: "archived" }, { operations: archivedPlant.id }]);
    expect(garden.activeIds()).toEqual(new Set([plant.id]));
  });

  it("should publish dormancy saved while a garden read is waiting to display", async () => {
    const previousPeriods: readonly Journal.DormancyPeriod[] = [];
    const refs: Refs = {
      updates: [],
      reads: [],
      histories: [{ kind: "garden", plant, page, periods: previousPeriods }],
    };
    const loader = buildJournalLoader(refs, {
      plants: Promise.resolve({ kind: "read", plants: [plant] }),
    });
    const periods = [
      {
        id: Journal.parseDormancyPeriodId("00000000-0000-4000-8000-000000000003"),
        startedAt: Journal.parseCalendarDate("2026-02-01"),
        endedAt: null,
      },
    ];

    await loader.loadGarden((update) => {
      refs.histories = [{ kind: "garden", plant, page, periods }];
      update();
      return Promise.resolve();
    });

    expect(refs.updates).toEqual([
      { components: [], mixes: [], pesticides: [] },
      { kind: "garden", histories: [{ kind: "garden", plant, page, periods }], archivedCount: 1 },
    ]);
    expect(loader.activeIds()).toEqual(new Set([plant.id]));
  });

  it("should discard a garden update deferred past a newer cemetery load", async () => {
    const refs: Refs = { updates: [], reads: [], histories: [] };
    const loader = buildJournalLoader(refs, {
      plants: Promise.resolve({ kind: "read", plants: [plant] }),
    });

    await loader.loadGarden(async (update) => {
      await loader.loadCemetery();
      update();
    });

    expect(refs.updates).toEqual([
      { components: [], mixes: [], pesticides: [] },
      {
        kind: "cemetery",
        histories: [{ kind: "cemetery", plant, page, dates: { kind: "empty" } }],
      },
    ]);
  });

  it("should fail the garden when any required read fails", async () => {
    const failure = Promise.resolve({ kind: "readFailed", reason: new Error("offline") } as const);
    const cases = [
      { stage: "plants", responses: { plants: failure }, catalogsPublished: false },
      { stage: "count", responses: { count: failure }, catalogsPublished: false },
      { stage: "components", responses: { components: failure }, catalogsPublished: false },
      { stage: "mixes", responses: { mixes: failure }, catalogsPublished: false },
      { stage: "pesticides", responses: { pesticides: failure }, catalogsPublished: false },
      { stage: "page", responses: { operations: failure }, catalogsPublished: true },
      { stage: "dormancy", responses: { dormancy: failure }, catalogsPublished: true },
    ];

    for (const scenario of cases) {
      const refs: Refs = { updates: [], reads: [], histories: [] };
      const loader = buildJournalLoader(refs, {
        plants: Promise.resolve({ kind: "read", plants: [plant] }),
        ...scenario.responses,
      });

      await loader.loadGarden((update) => {
        update();
        return Promise.resolve();
      });

      expect(refs.updates, scenario.stage).toEqual([
        ...(scenario.catalogsPublished ? [{ components: [], mixes: [], pesticides: [] }] : []),
        { kind: "failed" },
      ]);
    }
  });

  it("should fail the cemetery when any required read fails", async () => {
    const failure = Promise.resolve({ kind: "readFailed", reason: new Error("offline") } as const);
    const cases = [
      { stage: "plants", responses: { plants: failure } },
      { stage: "dates", responses: { dates: failure } },
      { stage: "page", responses: { operations: failure } },
    ];

    for (const scenario of cases) {
      const refs: Refs = { updates: [], reads: [], histories: [] };
      const loader = buildJournalLoader(refs, {
        plants: Promise.resolve({ kind: "read", plants: [plant] }),
        ...scenario.responses,
      });

      await loader.loadCemetery();

      expect(refs.updates, scenario.stage).toEqual([{ kind: "failed" }]);
    }
  });

  it("should reject an unknown plant ID without replacing active IDs", async () => {
    const samples: Journal.AttentionProjection["plants"][number][] = [];
    const refs: Refs = {
      updates: [],
      reads: [],
      histories: [],
      attention: { measuredAt: plant.registeredAt, plants: samples },
    };
    const loader = buildJournalLoader(refs, {
      plants: Promise.resolve({ kind: "read", plants: [plant] }),
    });
    const display = (update: () => void) => {
      update();
      return Promise.resolve();
    };
    await loader.loadGarden(display);
    const ids = loader.activeIds();
    samples.push({
      plant: Journal.parsePlantId("00000000-0000-4000-8000-000000000004"),
      watering: {
        kind: "unavailable",
        sampleCount: Journal.parseNonNegativeInt(0),
        maybeElapsed: null,
      },
    });

    await loader.loadGarden(display);

    expect(refs.updates.slice(2)).toEqual([
      { components: [], mixes: [], pesticides: [] },
      { kind: "failed" },
    ]);
    expect(ids).toEqual(new Set([plant.id]));
    expect(loader.activeIds()).toBe(ids);
  });

  it.each([
    { scenario: "garden list", view: "garden", read: "plants", catalogsPublished: false },
    { scenario: "garden page", view: "garden", read: "operations", catalogsPublished: true },
    { scenario: "cemetery list", view: "cemetery", read: "plants", catalogsPublished: false },
    { scenario: "cemetery page", view: "cemetery", read: "operations", catalogsPublished: false },
  ] as const)(
    "should ignore a superseded $scenario result",
    async ({ view, read, catalogsPublished }) => {
      const refs: Refs = { updates: [], reads: [], histories: [] };
      const readResult = { kind: "readFailed", reason: new Error("offline") } as const;
      let finishRead!: (value: typeof readResult) => void;
      const pendingRead = new Promise<typeof readResult>((resolve) => {
        finishRead = resolve;
      });
      const loader = buildJournalLoader(refs, {
        plants:
          read === "plants" ? pendingRead : Promise.resolve({ kind: "read", plants: [plant] }),
        ...(read === "operations" ? { operations: pendingRead } : {}),
      });
      const display = vi.fn((update: () => void) => {
        update();
        return Promise.resolve();
      });
      const load = view === "garden" ? loader.loadGarden(display) : loader.loadCemetery();
      await vi.waitFor(() => {
        expect(refs.reads).toContainEqual(
          read === "plants"
            ? { plants: view === "garden" ? undefined : "archived" }
            : { operations: plant.id },
        );
      });

      loader.ignorePendingLoadResults();
      finishRead(readResult);
      await load;

      expect(refs.updates).toEqual(
        catalogsPublished ? [{ components: [], mixes: [], pesticides: [] }] : [],
      );
      expect(display).not.toHaveBeenCalled();
    },
  );

  it("should ignore a superseded rejection and publish a current rejection", async () => {
    const refs: Refs = { updates: [], reads: [], histories: [] };
    let rejectStale!: (reason: Error) => void;
    let rejectCurrent!: (reason: Error) => void;
    const staleRead = new Promise<Journal.GetPlantsResult>((_, reject) => {
      rejectStale = reject;
    });
    const currentRead = new Promise<Journal.GetPlantsResult>((_, reject) => {
      rejectCurrent = reject;
    });
    const loader = buildJournalLoader(refs, {
      plants: vi
        .fn<Reads["plants"]["getPlants"]>()
        .mockReturnValueOnce(staleRead)
        .mockReturnValueOnce(currentRead),
    });

    const stale = loader.loadCemetery();
    const current = loader.loadCemetery();
    rejectStale(new Error("stale read failed"));
    await stale;

    expect(refs.updates).toEqual([]);

    rejectCurrent(new Error("current read failed"));
    await current;

    expect(refs.updates).toEqual([{ kind: "failed" }]);
  });
});

interface Refs {
  updates: unknown[];
  reads: ({ plants: Journal.PlantStatus | undefined } | { operations: Journal.PlantId })[];
  histories: readonly GardenHistory[];
  attention?: Journal.AttentionProjection;
}

type Reads = Parameters<typeof createJournalLoader>[0];

function buildJournalLoader(
  refs: Refs,
  {
    plants = Promise.resolve({ kind: "read", plants: [] }),
    count = Promise.resolve({ kind: "read", count: Journal.parseNonNegativeInt(1) }),
    dormancy = Promise.resolve({ kind: "read", periods: [] }),
    operations = Promise.resolve({ kind: "read", page: { operations: [], hasNextPage: false } }),
    dates = Promise.resolve({ kind: "read", dates: { kind: "empty" } }),
    components = Promise.resolve({ kind: "read", entries: [] }),
    mixes = Promise.resolve({ kind: "read", entries: [] }),
    pesticides = Promise.resolve({ kind: "read", entries: [] }),
  }: {
    plants?: ReturnType<Reads["plants"]["getPlants"]> | Reads["plants"]["getPlants"];
    count?: ReturnType<Reads["plants"]["getArchivedCount"]>;
    dormancy?: ReturnType<Reads["plants"]["getDormancy"]>;
    operations?: ReturnType<Reads["operations"]["getOperations"]>;
    dates?: ReturnType<Reads["operations"]["getOperationDates"]>;
    components?: ReturnType<Reads["substrates"]["getSubstrateComponents"]>;
    mixes?: ReturnType<Reads["substrates"]["getSubstrateMixes"]>;
    pesticides?: ReturnType<Reads["pesticideCatalog"]["list"]>;
  },
) {
  return createJournalLoader(
    {
      plants: {
        getPlants: (status) => {
          refs.reads.push({ plants: status });
          return typeof plants === "function" ? plants(status) : plants;
        },
        getArchivedCount: () => count,
        getDormancy: () => dormancy,
      },
      operations: {
        getOperations: (plant) => {
          refs.reads.push({ operations: plant });
          return operations;
        },
        getOperationDates: () => dates,
      },
      substrates: {
        getSubstrateComponents: () => components,
        getSubstrateMixes: () => mixes,
      },
      pesticideCatalog: { list: () => pesticides },
    },
    {
      histories: () => refs.histories,
      attention: () => refs.attention,
      recentlyArchived: () => new Set(),
      catalogs: (loaded) => refs.updates.push(loaded),
      publish: (result) => refs.updates.push(result),
    },
  );
}
