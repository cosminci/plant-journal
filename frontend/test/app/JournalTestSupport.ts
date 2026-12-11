import * as Journal from "../../src/domain/Journal";
import type { OperationClient } from "../../src/domain/Operation";
import type { PesticideClient } from "../../src/domain/PesticideCatalog";
import type { PlantClient } from "../../src/domain/Plant";
import type {
  FeedConnectionState,
  FeedEvent,
  PlantAttentionFeed,
} from "../../src/domain/PlantAttention";
import type { PlantPhotoClient } from "../../src/domain/PlantPhoto";
import type { SubstrateClient } from "../../src/domain/SubstrateCatalog";

export const noopPhotoClient: PlantPhotoClient = {
  contentUrl: (id, variant) => `/test-images/${variant}/${id}`,
  getPhotos: () => Promise.resolve({ kind: "readFailed", reason: new Error("noop") }),
  addPhoto: () => Promise.resolve({ kind: "addFailed", reason: new Error("noop") }),
  removePhoto: () => Promise.resolve({ kind: "removeFailed", reason: new Error("noop") }),
};

const perliteId = Journal.parseSubstrateComponentId("00000000-0000-4000-8000-000000000003");
const pineBarkId = Journal.parseSubstrateComponentId("00000000-0000-4000-8000-000000000004");
const substrateComponents: readonly Journal.SubstrateComponent[] = [
  {
    id: perliteId,
    data: { name: Journal.parseSubstrateComponentName("Perlite"), maybeInfo: null },
    status: "active",
  },
  {
    id: pineBarkId,
    data: { name: Journal.parseSubstrateComponentName("Pine bark"), maybeInfo: null },
    status: "active",
  },
];

export const buildFicus = (): Journal.Plant => ({
  id: Journal.parsePlantId("p1"),
  registeredAt: Journal.parseInstant("2026-02-01T00:00:00Z"),
  details: {
    species: Journal.parseSpecies("Ficus lyrata"),
    maybeNickname: Journal.parseNickname("Fern"),
    location: Journal.parseLocation("Balcony"),
    substrate: Journal.makeSubstrate([
      { component: perliteId, share: Journal.parsePercentage(100) },
    ]),
    status: "active",
  },
});

export const buildMonstera = (): Journal.Plant => ({
  id: Journal.parsePlantId("p2"),
  registeredAt: Journal.parseInstant("2026-02-01T00:00:00Z"),
  details: {
    species: Journal.parseSpecies("Monstera deliciosa"),
    maybeNickname: null,
    location: Journal.parseLocation("Kitchen"),
    substrate: Journal.makeSubstrate([
      { component: pineBarkId, share: Journal.parsePercentage(40) },
    ]),
    status: "active",
  },
});

export const buildCareOperation = ({
  id,
  date,
  moisture,
  maybeNote = null,
  actions = new Set(["watered"]),
  pesticides = new Set(),
}: {
  id: string;
  date: string;
  moisture: "dry" | "moderatePlus" | "wet";
  maybeNote?: string | null;
  actions?: ReadonlySet<Journal.ActionType>;
  pesticides?: ReadonlySet<Journal.PesticideId>;
}): Journal.Operation => ({
  id: Journal.parseOperationId(id),
  plant: Journal.parsePlantId("p1"),
  date: Journal.parseInstant(date),
  details: {
    kind: "care",
    actions,
    pesticides,
    moisture,
    maybeNote: maybeNote === null ? null : Journal.parseNote(maybeNote),
  },
});

export const buildRepotOperation = (id: string, date: string): Journal.Operation => ({
  id: Journal.parseOperationId(id),
  plant: Journal.parsePlantId("p1"),
  date: Journal.parseInstant(date),
  details: {
    kind: "repot",
    substrate: Journal.makeSubstrate([
      { component: perliteId, share: Journal.parsePercentage(100) },
    ]),
    maybeNote: null,
  },
});

export const buildOperationsReadResult = (
  operations: readonly Journal.Operation[] = [],
  hasNextPage = false,
): Journal.GetOperationsResult => ({
  kind: "read",
  page: { operations, hasNextPage },
});

export const buildJournal = ({
  attentionProjection,
  getPlantsResults,
  getOperationsByPlantId = {},
  logOperationResult = { kind: "loggingFailed", reason: new Error("unexpected write") },
  editOperationResult = { kind: "editFailed", reason: new Error("unexpected write") },
  deleteOperationResult = { kind: "deleteFailed", reason: new Error("unexpected write") },
  getSubstrateComponentsResult = { kind: "read", entries: substrateComponents },
  componentAddResult = { kind: "addFailed", reason: new Error("unexpected write") },
  componentEditResult = { kind: "editFailed", reason: new Error("unexpected write") },
  componentArchiveResult = { kind: "archiveFailed", reason: new Error("unexpected write") },
  getSubstrateMixesResult = { kind: "read", entries: [] },
  mixAddResult = { kind: "addFailed", reason: new Error("unexpected write") },
  mixDeleteResult = { kind: "deleteFailed", reason: new Error("unexpected write") },
  getPesticidesResult = { kind: "read", entries: [] },
  pesticideAddResult = { kind: "addFailed", reason: new Error("unexpected write") },
  pesticideEditResult = { kind: "editFailed", reason: new Error("unexpected write") },
  pesticideArchiveResult = { kind: "archiveFailed", reason: new Error("unexpected write") },
  loggedOperations = [],
  editedOperations = [],
  deletedOperationIds = [],
  addedComponents = [],
  editedComponents = [],
  archivedComponents = [],
  addedMixes = [],
  deletedMixes = [],
  addedPesticides = [],
  editedPesticides = [],
  archivedPesticides = [],
  operationWindows = [],
}: {
  attentionProjection?: Journal.AttentionProjection;
  getPlantsResults?: readonly [Journal.GetPlantsResult, ...Journal.GetPlantsResult[]];
  getOperationsByPlantId?: Readonly<
    Record<string, readonly [Journal.GetOperationsResult, ...Journal.GetOperationsResult[]]>
  >;
  logOperationResult?: Journal.LogOperationResult;
  editOperationResult?: Journal.EditOperationResult;
  deleteOperationResult?: Journal.DeleteOperationResult;
  getSubstrateComponentsResult?: Journal.CatalogReadResult<Journal.SubstrateComponent>;
  componentAddResult?: Journal.CatalogAddResult<Journal.SubstrateComponent>;
  componentEditResult?: Journal.SubstrateComponentEditResult;
  componentArchiveResult?: Journal.SubstrateComponentArchiveResult;
  getSubstrateMixesResult?: Journal.CatalogReadResult<Journal.SubstrateMix>;
  mixAddResult?: Journal.AddSubstrateMixResult;
  mixDeleteResult?: Journal.CatalogDeleteResult;
  getPesticidesResult?: Journal.CatalogReadResult<Journal.Pesticide>;
  pesticideAddResult?: Journal.CatalogAddResult<Journal.Pesticide>;
  pesticideEditResult?: Journal.PesticideEditResult;
  pesticideArchiveResult?: Journal.PesticideArchiveResult;
  loggedOperations?: {
    plantId: string;
    date: Journal.Instant;
    details: Journal.OperationDetails;
  }[];
  editedOperations?: { operationId: string; details: Journal.OperationDetails }[];
  deletedOperationIds?: Journal.OperationId[];
  addedComponents?: Journal.SubstrateComponentData[];
  editedComponents?: {
    id: Journal.SubstrateComponentId;
    data: Journal.SubstrateComponentData;
  }[];
  archivedComponents?: Journal.SubstrateComponentId[];
  addedMixes?: {
    name: Journal.SubstrateMixName;
    maybeNotes: Journal.SubstrateMixNotes | null;
    substrate: Journal.Substrate;
  }[];
  deletedMixes?: Journal.SubstrateMixId[];
  addedPesticides?: Journal.PesticideData[];
  editedPesticides?: { id: Journal.PesticideId; data: Journal.PesticideData }[];
  archivedPesticides?: Journal.PesticideId[];
  operationWindows?: { plantId: Journal.PlantId; window: Journal.OperationWindow }[];
} = {}): PlantClient &
  OperationClient &
  PlantAttentionFeed &
  SubstrateClient &
  PesticideClient & {
    pushAttention(projection: Journal.AttentionProjection): void;
    setAttentionConnection(state: FeedConnectionState): void;
  } => {
  let plantReads = 0;
  const defaultPlants = [buildFicus(), buildMonstera()].filter(
    (plant) =>
      attentionProjection === undefined ||
      attentionProjection.plants.some((sample) => sample.plant === plant.id),
  );
  const plantResponses = getPlantsResults ?? ([{ kind: "read", plants: defaultPlants }] as const);
  const operationReads = new Map<string, number>();
  const listeners: ((event: FeedEvent) => void)[] = [];

  const subscribe = (listener: (event: FeedEvent) => void) => {
    listeners.push(listener);
    listener({ kind: "connectionState", state: "connected" });
    if (attentionProjection !== undefined) {
      listener({ kind: "projection", projection: attentionProjection });
    }
    return () => {
      const idx = listeners.indexOf(listener);
      if (idx >= 0) listeners.splice(idx, 1);
    };
  };

  const pushAttention = (projection: Journal.AttentionProjection) => {
    for (const listener of [...listeners]) {
      listener({ kind: "projection", projection });
    }
  };

  const setAttentionConnection = (state: FeedConnectionState) => {
    for (const listener of [...listeners]) {
      listener({ kind: "connectionState", state });
    }
  };

  return {
    subscribe,
    pushAttention,
    setAttentionConnection,
    getPlants: () => Promise.resolve(readQueuedResult(plantResponses, plantReads++)),
    getDormancy: () => Promise.resolve({ kind: "read", periods: [] }),
    editDormancy: () =>
      Promise.resolve({ kind: "editFailed", reason: new Error("unexpected write") }),
    createPlant: () =>
      Promise.resolve({ kind: "createFailed", reason: new Error("unexpected write") }),
    getArchivedCount: () =>
      Promise.resolve({ kind: "read", count: Journal.parseNonNegativeInt(0) }),
    getOperationDates: () => Promise.resolve({ kind: "read", dates: { kind: "empty" } }),
    archivePlant: () =>
      Promise.resolve({ kind: "archiveFailed", reason: new Error("unexpected write") }),
    editPlant: () => Promise.resolve({ kind: "editFailed", reason: new Error("unexpected write") }),
    getOperations: (id, window) => {
      operationWindows.push({ plantId: id, window });
      const results = getOperationsByPlantId[id];
      if (results === undefined)
        return Promise.reject(new Error(`missing getOperations response for ${id}`));

      const readCount = operationReads.get(id) ?? 0;
      operationReads.set(id, readCount + 1);
      return Promise.resolve(readQueuedResult(results, readCount));
    },
    logOperation: (id, date, details) => {
      loggedOperations.push({ plantId: id, date, details });
      return Promise.resolve(logOperationResult);
    },
    editOperation: (id, details) => {
      editedOperations.push({ operationId: id, details });
      return Promise.resolve(editOperationResult);
    },
    deleteOperation: (id) => {
      deletedOperationIds.push(id);
      return Promise.resolve(deleteOperationResult);
    },
    getSubstrateComponents: () => Promise.resolve(getSubstrateComponentsResult),
    addSubstrateComponent: (data) => {
      addedComponents.push(data);
      return Promise.resolve(componentAddResult);
    },
    editSubstrateComponent: (id, data) => {
      editedComponents.push({ id, data });
      return Promise.resolve(componentEditResult);
    },
    archiveSubstrateComponent: (id) => {
      archivedComponents.push(id);
      return Promise.resolve(componentArchiveResult);
    },
    getSubstrateMixes: () => Promise.resolve(getSubstrateMixesResult),
    addSubstrateMix: (name, maybeNotes, substrate) => {
      addedMixes.push({ name, maybeNotes, substrate });
      return Promise.resolve(mixAddResult);
    },
    deleteSubstrateMix: (id) => {
      deletedMixes.push(id);
      return Promise.resolve(mixDeleteResult);
    },
    getPesticides: () => Promise.resolve(getPesticidesResult),
    addPesticide: (data) => {
      addedPesticides.push(data);
      return Promise.resolve(pesticideAddResult);
    },
    editPesticide: (id, data) => {
      editedPesticides.push({ id, data });
      return Promise.resolve(pesticideEditResult);
    },
    archivePesticide: (id) => {
      archivedPesticides.push(id);
      return Promise.resolve(pesticideArchiveResult);
    },
  };
};

export const buildJournalWithCemetery = (
  activePlants: readonly Journal.Plant[],
  archivedPlants: readonly Journal.Plant[],
  opts: Parameters<typeof buildJournal>[0] = {},
): ReturnType<typeof buildJournal> => {
  const base = buildJournal(opts);
  return {
    ...base,
    getPlants: (status?: string) =>
      Promise.resolve({
        kind: "read" as const,
        plants: status === "archived" ? archivedPlants : activePlants,
      }),
  };
};

const readQueuedResult = <Result>(
  results: readonly [Result, ...Result[]],
  readCount: number,
): Result => {
  const result = results.at(Math.min(readCount, results.length - 1));
  if (result === undefined) throw new Error("queued result is empty");
  return result;
};
