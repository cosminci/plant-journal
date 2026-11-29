import type * as Journal from "../domain/Journal";
import type { OperationTarget } from "../usecases/JournalCommands";

export const addPlantControlId = "add-plant";
export const gardenToggleControlId = "garden-toggle";
export const photosSheetCloseControlId = "photos-sheet-close";
export const changeDormancyControlId = "change-dormancy";
export const loadSubstrateMixSheetControlId = "load-substrate-mix-sheet";
export const buildPlantPhotosControlId = (id: Journal.PlantId) => `plant-photos-${id}`;
export const buildRemovePhotoControlId = (id: Journal.PhotoId) => `remove-photo-${id}`;
export const buildLogOperationControlId = (id: Journal.PlantId) => `log-operation-${id}`;
export const buildEditOperationControlId = (id: Journal.OperationId) => `edit-operation-${id}`;
export const buildDeleteOperationControlId = (id: Journal.OperationId) => `delete-operation-${id}`;
export const buildEditPlantControlId = (id: Journal.PlantId) => `edit-plant-${id}`;
export const buildArchivePlantControlId = (id: Journal.PlantId) => `archive-plant-${id}`;
export const addPesticideControlId = "add-pesticide";
export const buildEditPesticideControlId = (id: Journal.PesticideId) => `edit-pesticide-${id}`;
export const buildArchivePesticideControlId = (id: Journal.PesticideId) =>
  `archive-pesticide-${id}`;
export const addSubstrateComponentControlId = "add-substrate-component";
export const buildEditSubstrateComponentControlId = (
  index: number,
  id: Journal.SubstrateComponentId,
) => `edit-substrate-component-${String(index)}-${id}`;
export const buildArchiveSubstrateComponentControlId = (id: Journal.SubstrateComponentId) =>
  `archive-substrate-component-${id}`;
export const saveSubstrateMixControlId = "save-substrate-mix";
export const loadSubstrateMixControlId = "load-substrate-mix";
export const buildDeleteSubstrateMixControlId = (id: Journal.SubstrateMixId) =>
  `delete-substrate-mix-${id}`;

export const resolveOperationControlId = (target: OperationTarget) =>
  target.kind === "log"
    ? buildLogOperationControlId(target.plant)
    : buildEditOperationControlId(target.operation.id);
