type Brand<Value, Name extends string> = Value & { readonly __brand: Name };

export type PlantId = Brand<string, "PlantId">;
export type OperationId = Brand<string, "OperationId">;
export type DormancyPeriodId = Brand<string, "DormancyPeriodId">;
export type Species = Brand<string, "Species">;
export type Nickname = Brand<string, "Nickname">;
export type Location = Brand<string, "Location">;
export type Note = Brand<string, "Note">;
export type Instant = Brand<string, "Instant">;
export type Milliseconds = Brand<bigint, "Milliseconds">;
export type Percentage = Brand<number, "Percentage">;
export type SubstrateComponentId = Brand<string, "SubstrateComponentId">;
export type PesticideId = Brand<string, "PesticideId">;
export type SubstrateMixId = Brand<string, "SubstrateMixId">;
export type SubstrateComponentName = Brand<string, "SubstrateComponentName">;
export type SubstrateComponentInfo = Brand<string, "SubstrateComponentInfo">;
export type PesticideName = Brand<string, "PesticideName">;
export type PesticideInfo = Brand<string, "PesticideInfo">;
export type SubstrateMixName = Brand<string, "SubstrateMixName">;
export type SubstrateMixNotes = Brand<string, "SubstrateMixNotes">;

const parseText = <Name extends string>(value: unknown): Brand<string, Name> => {
  if (typeof value !== "string") throw new RangeError("invalid text");
  return value as Brand<string, Name>;
};

const parseNonBlank = <Name extends string>(value: unknown): Brand<string, Name> => {
  const validated = parseText<Name>(value);
  if (!/[\u0021-\uFFFF]/.test(validated)) throw new RangeError("invalid text");
  return validated;
};

const parseUuid = <Name extends string>(value: string): Brand<string, Name> => {
  if (!/^[\da-f]{8}-(?:[\da-f]{4}-){3}[\da-f]{12}$/i.test(value))
    throw new RangeError("invalid UUID");
  return value as Brand<string, Name>;
};

export const parsePlantId = (value: unknown): PlantId => parseNonBlank(value);
export const parseOperationId = (value: string): OperationId => parseNonBlank(value);
export const parseDormancyPeriodId = (value: string): DormancyPeriodId => parseText(value);
export const parseSpecies = (value: string): Species => parseNonBlank(value);
export const parseNickname = (value: string): Nickname => parseNonBlank(value);
export const parseLocation = (value: string): Location => parseNonBlank(value);
export const parseNote = (value: string): Note => parseText(value);

export const parseInstant = (value: unknown): Instant => {
  if (
    typeof value !== "string" ||
    !/^\d{4}-\d{2}-\d{2}T(?:[01]\d|2[0-3]):[0-5]\d:[0-5]\d(?:\.\d+)?(?:Z|[+-]\d{2}:\d{2})$/.test(
      value,
    ) ||
    !Number.isFinite(Date.parse(value))
  )
    throw new RangeError("invalid instant");
  parseCalendarDate(value.slice(0, 10));
  return value as Instant;
};

export type CalendarDate = Brand<string, "CalendarDate">;
export const parseCalendarDate = (value: string): CalendarDate => {
  if (
    !/^\d{4}-\d{2}-\d{2}$/.test(value) ||
    new Date(`${value}T00:00:00Z`).toJSON() !== `${value}T00:00:00.000Z`
  )
    throw new RangeError("invalid calendar date");
  return value as CalendarDate;
};
export const parseMilliseconds = (value: unknown): Milliseconds => {
  if (typeof value !== "string" || !/^[0-9]+$/.test(value))
    throw new RangeError("invalid milliseconds");
  return BigInt(value) as Milliseconds;
};
export const parsePercentage = (value: number): Percentage => {
  if (!Number.isInteger(value) || value < 1 || value > 100)
    throw new RangeError("invalid percentage");
  return value as Percentage;
};
export const parseSubstrateComponentId = (value: string): SubstrateComponentId => parseUuid(value);
export const parsePesticideId = (value: string): PesticideId => parseUuid(value);
export const parseSubstrateMixId = (value: string): SubstrateMixId => parseUuid(value);
export const parseSubstrateComponentName = (value: string): SubstrateComponentName =>
  parseText(value);
export const parseSubstrateComponentInfo = (value: string): SubstrateComponentInfo =>
  parseText(value);
export const parsePesticideName = (value: string): PesticideName => parseText(value);
export const parsePesticideInfo = (value: string): PesticideInfo => parseText(value);
export const parseSubstrateMixName = (value: string): SubstrateMixName => parseText(value);
export const parseSubstrateMixNotes = (value: string): SubstrateMixNotes => parseText(value);

export type NonNegativeInt = Brand<number, "NonNegativeInt">;
export type PositiveInt = Brand<number, "PositiveInt">;

export const parseNonNegativeInt = (value: unknown): NonNegativeInt => {
  if (typeof value !== "number" || !Number.isSafeInteger(value) || value < 0)
    throw new RangeError("invalid non-negative integer");
  return value as NonNegativeInt;
};

export const parsePositiveInt = (value: number): PositiveInt => {
  if (!Number.isSafeInteger(value) || value < 1) throw new RangeError("invalid positive integer");
  return value as PositiveInt;
};

export const pesticideTypes = ["fungicide", "insecticide", "treatment"] as const;
export type PesticideType = (typeof pesticideTypes)[number];

export const pesticideStatuses = ["active", "archived"] as const;
export type PesticideStatus = (typeof pesticideStatuses)[number];

export const plantStatuses = ["active", "archived"] as const;
export type PlantStatus = (typeof plantStatuses)[number];

export const actionTypes = [
  "watered",
  "showered",
  "fertilized",
  "pesticide",
  "pruned",
  "noAction",
] as const;
export type ActionType = (typeof actionTypes)[number];

export const moistureLevels = ["wet", "moderatePlus", "moderateMinus", "dry", "noReading"] as const;
export type MoistureLevel = (typeof moistureLevels)[number];

export interface SubstratePart {
  readonly component: SubstrateComponentId;
  readonly share: Percentage;
}

export type Substrate = Brand<readonly [SubstratePart, ...SubstratePart[]], "Substrate">;
export const makeSubstrate = (parts: readonly SubstratePart[]): Substrate => {
  const [first, ...rest] = parts;
  if (first === undefined) throw new RangeError("empty substrate");
  if (new Set(parts.map((part) => part.component)).size !== parts.length)
    throw new RangeError("duplicate substrate component");
  if (parts.reduce((total, part) => total + part.share, 0) > 100)
    throw new RangeError("substrate total exceeds 100");
  const validated: readonly [SubstratePart, ...SubstratePart[]] = [first, ...rest];
  return validated as Substrate;
};

export const substrateComponentStatuses = ["active", "archived"] as const;
export type SubstrateComponentStatus = (typeof substrateComponentStatuses)[number];

export interface SubstrateComponentData {
  readonly name: SubstrateComponentName;
  readonly maybeInfo: SubstrateComponentInfo | null;
}

export interface SubstrateComponent {
  readonly id: SubstrateComponentId;
  readonly data: SubstrateComponentData;
  readonly status: SubstrateComponentStatus;
}

export interface PesticideData {
  readonly name: PesticideName;
  readonly type: PesticideType;
  readonly maybeInfo: PesticideInfo | null;
}

export interface Pesticide {
  readonly id: PesticideId;
  readonly data: PesticideData;
  readonly status: PesticideStatus;
}

export interface SubstrateMix {
  readonly id: SubstrateMixId;
  readonly name: SubstrateMixName;
  readonly maybeNotes: SubstrateMixNotes | null;
  readonly substrate: Substrate;
}

export interface PlantDetails {
  readonly species: Species;
  readonly maybeNickname: Nickname | null;
  readonly location: Location;
  readonly substrate: Substrate;
  readonly status: PlantStatus;
}

export interface Plant {
  readonly id: PlantId;
  readonly details: PlantDetails;
  readonly registeredAt: Instant;
}

export interface DormancyPeriod {
  readonly id: DormancyPeriodId;
  readonly startedAt: CalendarDate;
  readonly endedAt: CalendarDate | null;
}

export type DormancyEdit =
  | { readonly kind: "start" }
  | { readonly kind: "end" }
  | { readonly kind: "correctDates"; readonly periods: readonly DormancyPeriod[] };

export type GetDormancyResult =
  | { readonly kind: "read"; readonly periods: readonly DormancyPeriod[] }
  | { readonly kind: "readFailed"; readonly reason: Error };

export type EditDormancyResult =
  | { readonly kind: "edited"; readonly periods: readonly DormancyPeriod[] }
  | { readonly kind: "invalid" }
  | { readonly kind: "plantMissing" }
  | { readonly kind: "editFailed"; readonly reason: Error };

export type NewPlantDetails = Pick<
  PlantDetails,
  "species" | "maybeNickname" | "location" | "substrate"
>;

export type WateringAttention =
  | {
      readonly kind: "unavailable";
      readonly sampleCount: NonNegativeInt;
      readonly maybeElapsed: Milliseconds | null;
    }
  | {
      readonly kind: "current";
      readonly sampleCount: NonNegativeInt;
      readonly averageInterval: Milliseconds;
      readonly elapsed: Milliseconds;
    }
  | {
      readonly kind: "overdue";
      readonly sampleCount: NonNegativeInt;
      readonly averageInterval: Milliseconds;
      readonly elapsed: Milliseconds;
    }
  | {
      readonly kind: "redAlert";
      readonly sampleCount: NonNegativeInt;
      readonly averageInterval: Milliseconds;
      readonly elapsed: Milliseconds;
    };

export interface PlantAttention {
  readonly plant: Plant;
  readonly watering: WateringAttention;
}

export interface AttentionSample {
  readonly plant: PlantId;
  readonly watering: WateringAttention;
}

export interface AttentionProjection {
  readonly measuredAt: Instant;
  readonly plants: readonly AttentionSample[];
}

export interface CareOperationDetails {
  readonly kind: "care";
  readonly actions: ReadonlySet<ActionType>;
  readonly pesticides: ReadonlySet<PesticideId>;
  readonly moisture: MoistureLevel;
  readonly maybeNote: Note | null;
}

export interface RepotOperationDetails {
  readonly kind: "repot";
  readonly substrate: Substrate;
  readonly maybeNote: Note | null;
}

export type OperationDetails = CareOperationDetails | RepotOperationDetails;

export interface Operation {
  readonly id: OperationId;
  readonly plant: PlantId;
  readonly date: Instant;
  readonly details: OperationDetails;
}

export interface OperationWindow {
  readonly offset: NonNegativeInt;
  readonly size: PositiveInt;
}

export interface OperationPage {
  readonly operations: readonly Operation[];
  readonly hasNextPage: boolean;
}

export type OperationDates =
  | { readonly kind: "empty" }
  | { readonly kind: "recorded"; readonly first: Instant; readonly last: Instant };

export type GetPlantsResult =
  | { readonly kind: "read"; readonly plants: readonly Plant[] }
  | { readonly kind: "readFailed"; readonly reason: Error };

export type CreatePlantResult =
  | { readonly kind: "created"; readonly plant: Plant }
  | { readonly kind: "unknownComponent" }
  | { readonly kind: "catalogReadFailed"; readonly reason: Error }
  | { readonly kind: "createFailed"; readonly reason: Error };

export type GetArchivedCountResult =
  | { readonly kind: "read"; readonly count: NonNegativeInt }
  | { readonly kind: "readFailed"; readonly reason: Error };

export type GetOperationDatesResult =
  | { readonly kind: "read"; readonly dates: OperationDates }
  | { readonly kind: "readFailed"; readonly reason: Error };

export type ArchivePlantResult =
  | { readonly kind: "archived" }
  | { readonly kind: "plantMissing" }
  | { readonly kind: "alreadyArchived" }
  | { readonly kind: "archiveFailed"; readonly reason: Error };

export type EditPlantResult =
  | { readonly kind: "edited" }
  | { readonly kind: "plantMissing" }
  | { readonly kind: "plantArchived" }
  | { readonly kind: "unknownComponent" }
  | { readonly kind: "catalogReadFailed"; readonly reason: Error }
  | { readonly kind: "editFailed"; readonly reason: Error };

export type GetOperationsResult =
  | { readonly kind: "read"; readonly page: OperationPage }
  | { readonly kind: "readFailed"; readonly reason: Error };

export type LogOperationResult =
  | { readonly kind: "logged"; readonly id: OperationId }
  | { readonly kind: "plantArchived" }
  | { readonly kind: "loggingFailed"; readonly reason: Error };

export type EditOperationResult =
  | { readonly kind: "edited"; readonly operation: Operation }
  | { readonly kind: "operationMissing" }
  | { readonly kind: "operationTypeMismatch" }
  | { readonly kind: "editFailed"; readonly reason: Error };

export type DeleteOperationResult =
  | { readonly kind: "deleted" }
  | { readonly kind: "operationMissing" }
  | { readonly kind: "cannotDeleteLatestRepot" }
  | { readonly kind: "deleteFailed"; readonly reason: Error };

export type CatalogReadResult<A> =
  | { readonly kind: "read"; readonly entries: readonly A[] }
  | { readonly kind: "readFailed"; readonly reason: Error };

export type CatalogAddResult<A> =
  | { readonly kind: "added"; readonly entry: A }
  | { readonly kind: "addFailed"; readonly reason: Error };

export type SubstrateComponentEditResult =
  | { readonly kind: "edited"; readonly entry: SubstrateComponent }
  | { readonly kind: "componentMissing" }
  | { readonly kind: "componentArchived" }
  | { readonly kind: "editFailed"; readonly reason: Error };

export type SubstrateComponentArchiveResult =
  | { readonly kind: "archived"; readonly entry: SubstrateComponent }
  | { readonly kind: "componentMissing" }
  | { readonly kind: "alreadyArchived" }
  | { readonly kind: "archiveFailed"; readonly reason: Error };

export type PesticideEditResult =
  | { readonly kind: "edited"; readonly entry: Pesticide }
  | { readonly kind: "pesticideMissing" }
  | { readonly kind: "pesticideArchived" }
  | { readonly kind: "editFailed"; readonly reason: Error };

export type PesticideArchiveResult =
  | { readonly kind: "archived"; readonly entry: Pesticide }
  | { readonly kind: "pesticideMissing" }
  | { readonly kind: "alreadyArchived" }
  | { readonly kind: "archiveFailed"; readonly reason: Error };

export type CatalogDeleteResult =
  { readonly kind: "deleted" } | { readonly kind: "deleteFailed"; readonly reason: Error };

export type AddSubstrateMixResult =
  | { readonly kind: "added"; readonly entry: SubstrateMix }
  | { readonly kind: "duplicateSubstrate" }
  | { readonly kind: "addFailed"; readonly reason: Error };

export type PhotoId = Brand<string, "PhotoId">;
export const parsePhotoId = (value: string): PhotoId => parseUuid(value);

export interface PlantPhoto {
  readonly id: PhotoId;
  readonly capturedAt: Instant;
}

export interface PhotoWindow {
  readonly offset: NonNegativeInt;
  readonly size: PositiveInt;
}

export interface PhotoPage {
  readonly photos: readonly PlantPhoto[];
  readonly hasNextPage: boolean;
}

export type GetPhotosResult =
  | { readonly kind: "read"; readonly page: PhotoPage }
  | { readonly kind: "readFailed"; readonly reason: Error };

export type AddPhotoResult =
  | { readonly kind: "added"; readonly photo: PlantPhoto }
  | { readonly kind: "plantMissing" }
  | { readonly kind: "unsupportedMediaType" }
  | { readonly kind: "tooLarge" }
  | { readonly kind: "addFailed"; readonly reason: Error };

export type RemovePhotoResult =
  | { readonly kind: "removed" }
  | { readonly kind: "photoMissing" }
  | { readonly kind: "removeFailed"; readonly reason: Error };
