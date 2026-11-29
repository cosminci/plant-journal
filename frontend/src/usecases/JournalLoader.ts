import * as Journal from "../domain/Journal";
import type { OperationClient } from "../domain/Operation";
import type { PesticideClient } from "../domain/PesticideCatalog";
import type { PlantClient } from "../domain/Plant";
import type { SubstrateClient } from "../domain/SubstrateCatalog";
import { isAttentionProjectionValid } from "./AttentionProjection";

export const openDormancyPeriod = (
  periods: readonly Journal.DormancyPeriod[],
): Journal.DormancyPeriod | undefined => periods.find((period) => period.endedAt === null);

export interface GardenHistory {
  readonly kind: "garden";
  readonly plant: Journal.Plant;
  readonly page: Journal.OperationPage;
  readonly periods: readonly Journal.DormancyPeriod[];
}

export interface CemeteryHistory {
  readonly kind: "cemetery";
  readonly plant: Journal.Plant;
  readonly dates: Journal.OperationDates;
  readonly page: Journal.OperationPage;
}

export const recentOperationCount = Journal.positiveInt(3);
const recentWindow = { offset: Journal.nonNegativeInt(0), size: recentOperationCount };

type LoadResult =
  | { kind: "garden"; histories: readonly GardenHistory[]; count: Journal.NonNegativeInt }
  | { kind: "cemetery"; histories: readonly CemeteryHistory[] }
  | { kind: "failed" };

interface JournalReads {
  readonly plants: Pick<PlantClient, "getPlants" | "getArchivedCount" | "getDormancy">;
  readonly operations: Pick<OperationClient, "getOperations" | "getOperationDates">;
  readonly substrates: Pick<SubstrateClient, "getSubstrateComponents" | "getSubstrateMixes">;
  readonly pesticideCatalog: Pick<PesticideClient, "getPesticides">;
}

interface JournalUpdates {
  histories(): readonly GardenHistory[];
  attention(): Journal.AttentionProjection | undefined;
  recentlyArchived(): ReadonlySet<Journal.PlantId>;
  catalogs(catalogs: {
    components: readonly Journal.SubstrateComponent[];
    mixes: readonly Journal.SubstrateMix[];
    pesticides: readonly Journal.Pesticide[];
  }): void;
  publish(result: LoadResult): void;
}

export const createJournalLoader = (ports: JournalReads, updates: JournalUpdates) => {
  let version = 0;
  let activeIds: ReadonlySet<Journal.PlantId> | undefined;
  const fail = () => {
    updates.publish({ kind: "failed" });
  };
  const latest = async (load: (isCurrent: () => boolean) => Promise<void>) => {
    const request = ++version;
    const isCurrent = () => request === version;
    try {
      await load(isCurrent);
    } catch {
      if (isCurrent()) fail();
    }
  };

  return {
    cancel: () => {
      ++version;
    },
    activeIds: () => activeIds,
    loadGarden: (display: (update: () => void) => Promise<void>) =>
      latest(async (isCurrent) => {
        const previous = new Map(
          updates.histories().map(({ plant, periods }) => [plant.id, periods]),
        );
        const { plants, operations, substrates, pesticideCatalog } = ports;
        const [garden, count, components, mixes, pesticides] = await Promise.all([
          plants.getPlants(),
          plants.getArchivedCount(),
          substrates.getSubstrateComponents(),
          substrates.getSubstrateMixes(),
          pesticideCatalog.getPesticides(),
        ]);
        if (!isCurrent()) return;
        if (
          garden.kind !== "read" ||
          count.kind !== "read" ||
          components.kind !== "read" ||
          mixes.kind !== "read" ||
          pesticides.kind !== "read"
        ) {
          fail();
          return;
        }
        updates.catalogs({
          components: components.entries,
          mixes: mixes.entries,
          pesticides: pesticides.entries,
        });
        const ids = new Set(garden.plants.map((plant) => plant.id));
        const attention = updates.attention();
        if (
          attention !== undefined &&
          !isAttentionProjectionValid(attention, ids, updates.recentlyArchived())
        ) {
          fail();
          return;
        }
        activeIds = ids;

        const records = await Promise.all(
          garden.plants.map(async (plant) => {
            const [operationsResult, dormancy] = await Promise.all([
              operations.getOperations(plant.id, recentWindow),
              plants.getDormancy(plant.id),
            ]);
            return { plant, operationsResult, dormancy };
          }),
        );
        if (!isCurrent()) return;
        await display(() => {
          if (!isCurrent()) return;
          const saved = new Map(
            updates
              .histories()
              .filter(({ plant, periods }) => previous.get(plant.id) !== periods)
              .map(({ plant, periods }) => [plant.id, periods]),
          );
          const histories: GardenHistory[] = [];
          for (const { plant, operationsResult, dormancy } of records) {
            const periods =
              saved.get(plant.id) ?? (dormancy.kind === "read" ? dormancy.periods : undefined);
            if (operationsResult.kind !== "read" || periods === undefined) {
              fail();
              return;
            }
            histories.push({ kind: "garden", plant, page: operationsResult.page, periods });
          }
          updates.publish({ kind: "garden", histories, count: count.count });
        });
      }),
    loadCemetery: () =>
      latest(async (isCurrent) => {
        const { plants, operations } = ports;
        const cemetery = await plants.getPlants("archived");
        if (!isCurrent()) return;
        if (cemetery.kind !== "read") {
          fail();
          return;
        }
        const records = await Promise.all(
          cemetery.plants.map(async (plant) => {
            const [dates, page] = await Promise.all([
              operations.getOperationDates(plant.id),
              operations.getOperations(plant.id, recentWindow),
            ]);
            return { plant, dates, page };
          }),
        );
        if (!isCurrent()) return;
        const histories: CemeteryHistory[] = [];
        for (const { plant, dates, page } of records) {
          if (dates.kind !== "read" || page.kind !== "read") {
            fail();
            return;
          }
          histories.push({ kind: "cemetery", plant, dates: dates.dates, page: page.page });
        }
        updates.publish({ kind: "cemetery", histories });
      }),
  };
};
