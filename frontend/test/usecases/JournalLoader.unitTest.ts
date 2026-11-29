import { describe, expect, it, vi } from "vitest";
import * as Journal from "../../src/domain/Journal";
import { createJournalLoader } from "../../src/usecases/JournalLoader";
import { buildFicus } from "../app/JournalTestSupport";

const plant = buildFicus();
const page = { operations: [], hasNextPage: false };
const plantReadResult = { kind: "read", plants: [plant] } as const;
const emptyCatalogResult = { kind: "read", entries: [] } as const;
const readFailure = { kind: "readFailed", reason: new Error("offline") } as const;
const catalogs = { components: [], mixes: [], pesticides: [] };
const displayImmediately = (update: () => void) => {
  update();
  return Promise.resolve();
};
const createDeferred = <A>() => {
  let resolve!: (value: A) => void;
  const promise = new Promise<A>((done) => {
    resolve = done;
  });
  return { promise, resolve };
};

const buildLoaderTestHarness = (attention?: Journal.AttentionProjection) => {
  const updates: unknown[] = [];
  const ports: Parameters<typeof createJournalLoader>[0] = {
    plants: {
      getPlants: () => Promise.resolve<Journal.GetPlantsResult>(plantReadResult),
      getArchivedCount: () =>
        Promise.resolve({ kind: "read", count: Journal.parseNonNegativeInt(1) } as const),
      getDormancy: () => Promise.resolve<Journal.GetDormancyResult>({ kind: "read", periods: [] }),
    },
    operations: {
      getOperations: () => Promise.resolve({ kind: "read", page } as const),
      getOperationDates: () => Promise.resolve({ kind: "read", dates: { kind: "empty" } } as const),
    },
    substrates: {
      getSubstrateComponents: () => Promise.resolve(emptyCatalogResult),
      getSubstrateMixes: () => Promise.resolve(emptyCatalogResult),
    },
    pesticideCatalog: { getPesticides: () => Promise.resolve(emptyCatalogResult) },
  };
  let periods: readonly Journal.DormancyPeriod[] = [];
  const loader = createJournalLoader(ports, {
    histories: () => [{ kind: "garden", plant, page, periods }],
    attention: () => attention,
    recentlyArchived: () => new Set(),
    catalogs: (loaded) => updates.push(loaded),
    publish: (result) => updates.push(result),
  });
  return {
    loader,
    ports,
    updates,
    savePeriods: (saved: readonly Journal.DormancyPeriod[]) => {
      periods = saved;
    },
  };
};

describe("JournalLoader", () => {
  it.each(["plants", "count", "components", "mixes", "pesticides", "page", "dormancy"] as const)(
    "should fail the garden when the %s read fails",
    async (stage) => {
      const { loader, ports, updates } = buildLoaderTestHarness();
      const rejectRead = () => Promise.resolve(readFailure);
      if (stage === "plants") ports.plants.getPlants = rejectRead;
      if (stage === "count") ports.plants.getArchivedCount = rejectRead;
      if (stage === "components") ports.substrates.getSubstrateComponents = rejectRead;
      if (stage === "mixes") ports.substrates.getSubstrateMixes = rejectRead;
      if (stage === "pesticides") ports.pesticideCatalog.getPesticides = rejectRead;
      if (stage === "page") ports.operations.getOperations = rejectRead;
      if (stage === "dormancy") ports.plants.getDormancy = rejectRead;

      await loader.loadGarden(displayImmediately);

      expect(updates).toEqual([
        ...(stage === "page" || stage === "dormancy" ? [catalogs] : []),
        { kind: "failed" },
      ]);
    },
  );

  it.each(["plants", "dates", "page"] as const)(
    "should fail the cemetery on a %s failure",
    async (stage) => {
      const { loader, ports, updates } = buildLoaderTestHarness();
      const rejectRead = () => Promise.resolve(readFailure);
      if (stage === "plants") ports.plants.getPlants = rejectRead;
      if (stage === "dates") ports.operations.getOperationDates = rejectRead;
      if (stage === "page") ports.operations.getOperations = rejectRead;

      await loader.loadCemetery();

      expect(updates).toEqual([{ kind: "failed" }]);
    },
  );

  it("should fail an invalid projection without replacing active IDs", async () => {
    const samples: Journal.AttentionProjection["plants"][number][] = [];
    const { loader, updates } = buildLoaderTestHarness({
      measuredAt: plant.registeredAt,
      plants: samples,
    });
    await loader.loadGarden(displayImmediately);
    const ids = loader.activeIds();
    samples.push({
      plant: Journal.parsePlantId("00000000-0000-4000-8000-000000000004"),
      watering: {
        kind: "unavailable",
        sampleCount: Journal.parseNonNegativeInt(0),
        maybeElapsed: null,
      },
    });

    await loader.loadGarden(displayImmediately);

    expect(updates.slice(2)).toEqual([catalogs, { kind: "failed" }]);
    expect(ids).toEqual(new Set([plant.id]));
    expect(loader.activeIds()).toBe(ids);
  });

  it.each(["garden list", "garden page", "cemetery list", "cemetery page"] as const)(
    "should ignore a superseded %s result",
    async (stage) => {
      const { loader, ports, updates } = buildLoaderTestHarness();
      const started = createDeferred<undefined>();
      const result = createDeferred<typeof readFailure>();
      const read = () => {
        started.resolve(undefined);
        return result.promise;
      };
      if (stage.endsWith("list")) ports.plants.getPlants = read;
      else ports.operations.getOperations = read;
      const render = vi.fn(displayImmediately);
      const load = stage.startsWith("garden") ? loader.loadGarden(render) : loader.loadCemetery();
      await started.promise;

      loader.cancel();
      result.resolve(readFailure);
      await load;

      expect(updates).toEqual(stage === "garden page" ? [catalogs] : []);
      expect(render).not.toHaveBeenCalled();
    },
  );
  it("should publish the dormancy saved while a garden read is waiting to display", async () => {
    const { loader, updates, savePeriods } = buildLoaderTestHarness();
    const periods = [
      {
        id: Journal.parseDormancyPeriodId("00000000-0000-4000-8000-000000000003"),
        startedAt: Journal.parseCalendarDate("2026-02-01"),
        endedAt: null,
      },
    ];

    await loader.loadGarden((update) => {
      savePeriods(periods);
      return displayImmediately(update);
    });

    expect(updates).toEqual([
      { components: [], mixes: [], pesticides: [] },
      { kind: "garden", histories: [{ kind: "garden", plant, page, periods }], count: 1 },
    ]);
    expect(loader.activeIds()).toEqual(new Set([plant.id]));
  });

  it("should discard a garden update deferred past a newer cemetery load", async () => {
    const { loader, updates } = buildLoaderTestHarness();

    await loader.loadGarden(async (update) => {
      await loader.loadCemetery();
      update();
    });

    expect(updates).toEqual([
      { components: [], mixes: [], pesticides: [] },
      {
        kind: "cemetery",
        histories: [{ kind: "cemetery", plant, page, dates: { kind: "empty" } }],
      },
    ]);
  });

  it("should ignore a superseded rejection and publish a current rejection", async () => {
    const { loader, ports, updates } = buildLoaderTestHarness();
    ports.plants.getPlants = () => Promise.reject(new Error("offline"));

    const stale = loader.loadCemetery();
    loader.cancel();
    const current = loader.loadCemetery();
    await Promise.all([stale, current]);

    expect(updates).toEqual([{ kind: "failed" }]);
  });
});
