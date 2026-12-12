import * as Journal from "../domain/Journal";
import type { OperationClient } from "../domain/Operation";
import type { PesticideClient } from "../domain/PesticideCatalog";
import type { PlantClient } from "../domain/Plant";
import type { SubstrateClient } from "../domain/SubstrateCatalog";
import { hasUniqueKnownPlantIds } from "./AttentionProjection";

export const findOpenDormancyPeriod = (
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

export const recentOperationPageSize = Journal.parsePositiveInt(3);
const recentWindow = { offset: Journal.parseNonNegativeInt(0), size: recentOperationPageSize };

type LoadResult =
  | { kind: "garden"; histories: readonly GardenHistory[]; archivedCount: Journal.NonNegativeInt }
  | { kind: "cemetery"; histories: readonly CemeteryHistory[] }
  | { kind: "failed" };

interface JournalReads {
  readonly plants: Pick<PlantClient, "getPlants" | "getArchivedCount" | "getDormancy">;
  readonly operations: Pick<OperationClient, "getOperations" | "getOperationDates">;
  readonly substrates: Pick<SubstrateClient, "getSubstrateComponents" | "getSubstrateMixes">;
  readonly pesticideCatalog: Pick<PesticideClient, "list">;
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
  let loadVersion = 0;
  let activeIds: ReadonlySet<Journal.PlantId> | undefined;
  const publishLoadFailure = () => {
    updates.publish({ kind: "failed" });
  };
  const loadLatest = async (load: (isCurrent: () => boolean) => Promise<void>) => {
    const requestVersion = ++loadVersion;
    const isCurrent = () => requestVersion === loadVersion;
    try {
      await load(isCurrent);
    } catch {
      if (isCurrent()) publishLoadFailure();
    }
  };

  return {
    ignorePendingLoadResults: () => {
      ++loadVersion;
    },
    activeIds: () => activeIds,
    loadGarden: (display: (update: () => void) => Promise<void>) =>
      loadLatest(async (isCurrent) => {
        const previousPeriodsByPlant = new Map(
          updates.histories().map(({ plant, periods }) => [plant.id, periods]),
        );
        const { plants, operations, substrates, pesticideCatalog } = ports;
        const [gardenResult, archivedCountResult, componentsResult, mixesResult, pesticidesResult] =
          await Promise.all([
            plants.getPlants(),
            plants.getArchivedCount(),
            substrates.getSubstrateComponents(),
            substrates.getSubstrateMixes(),
            pesticideCatalog.list(),
          ]);
        if (!isCurrent()) return;
        if (
          gardenResult.kind !== "read" ||
          archivedCountResult.kind !== "read" ||
          componentsResult.kind !== "read" ||
          mixesResult.kind !== "read" ||
          pesticidesResult.kind !== "read"
        ) {
          publishLoadFailure();
          return;
        }
        updates.catalogs({
          components: componentsResult.entries,
          mixes: mixesResult.entries,
          pesticides: pesticidesResult.entries,
        });
        const gardenPlantIds = new Set(gardenResult.plants.map((plant) => plant.id));
        const maybeAttention = updates.attention();
        if (
          maybeAttention !== undefined &&
          !hasUniqueKnownPlantIds(maybeAttention, gardenPlantIds, updates.recentlyArchived())
        ) {
          publishLoadFailure();
          return;
        }
        activeIds = gardenPlantIds;

        const gardenReads = await Promise.all(
          gardenResult.plants.map(async (plant) => {
            const [operationsResult, dormancyResult] = await Promise.all([
              operations.getOperations(plant.id, recentWindow),
              plants.getDormancy(plant.id),
            ]);
            return { plant, operationsResult, dormancyResult };
          }),
        );
        if (!isCurrent()) return;
        await display(() => {
          if (!isCurrent()) return;
          const savedPeriodsByPlant = new Map(
            updates
              .histories()
              .filter(({ plant, periods }) => previousPeriodsByPlant.get(plant.id) !== periods)
              .map(({ plant, periods }) => [plant.id, periods]),
          );
          const histories: GardenHistory[] = [];
          for (const { plant, operationsResult, dormancyResult } of gardenReads) {
            const maybePeriods =
              savedPeriodsByPlant.get(plant.id) ??
              (dormancyResult.kind === "read" ? dormancyResult.periods : undefined);
            if (operationsResult.kind !== "read" || maybePeriods === undefined) {
              publishLoadFailure();
              return;
            }
            histories.push({
              kind: "garden",
              plant,
              page: operationsResult.page,
              periods: maybePeriods,
            });
          }
          updates.publish({ kind: "garden", histories, archivedCount: archivedCountResult.count });
        });
      }),
    loadCemetery: () =>
      loadLatest(async (isCurrent) => {
        const { plants, operations } = ports;
        const cemeteryResult = await plants.getPlants("archived");
        if (!isCurrent()) return;
        if (cemeteryResult.kind !== "read") {
          publishLoadFailure();
          return;
        }
        const cemeteryReads = await Promise.all(
          cemeteryResult.plants.map(async (plant) => {
            const [datesResult, operationsResult] = await Promise.all([
              operations.getOperationDates(plant.id),
              operations.getOperations(plant.id, recentWindow),
            ]);
            return { plant, datesResult, operationsResult };
          }),
        );
        if (!isCurrent()) return;
        const histories: CemeteryHistory[] = [];
        for (const { plant, datesResult, operationsResult } of cemeteryReads) {
          if (datesResult.kind !== "read" || operationsResult.kind !== "read") {
            publishLoadFailure();
            return;
          }
          histories.push({
            kind: "cemetery",
            plant,
            dates: datesResult.dates,
            page: operationsResult.page,
          });
        }
        updates.publish({ kind: "cemetery", histories });
      }),
  };
};
