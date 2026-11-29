import type * as Journal from "../domain/Journal";
import type { OperationTarget } from "../usecases/JournalCommands";

export const addPlantControlId = "add-plant";
export const gardenToggleControlId = "garden-toggle";
export const photosSheetCloseControlId = "photos-sheet-close";
export const changeDormancyControlId = "change-dormancy";
export const loadSubstrateMixSheetControlId = "load-substrate-mix-sheet";
export const plantPhotosControlId = (id: Journal.PlantId) => `plant-photos-${id}`;
export const removePhotoControlId = (id: Journal.PhotoId) => `remove-photo-${id}`;
export const logOperationControlId = (id: Journal.PlantId) => `log-operation-${id}`;
export const editOperationControlId = (id: Journal.OperationId) => `edit-operation-${id}`;
export const deleteOperationControlId = (id: Journal.OperationId) => `delete-operation-${id}`;
export const editPlantControlId = (id: Journal.PlantId) => `edit-plant-${id}`;
export const archivePlantControlId = (id: Journal.PlantId) => `archive-plant-${id}`;
export const addPesticideControlId = "add-pesticide";
export const editPesticideControlId = (id: Journal.PesticideId) => `edit-pesticide-${id}`;
export const archivePesticideControlId = (id: Journal.PesticideId) => `archive-pesticide-${id}`;
export const addSubstrateComponentControlId = "add-substrate-component";
export const editSubstrateComponentControlId = (index: number, id: Journal.SubstrateComponentId) =>
  `edit-substrate-component-${String(index)}-${id}`;
export const archiveSubstrateComponentControlId = (id: Journal.SubstrateComponentId) =>
  `archive-substrate-component-${id}`;
export const saveSubstrateMixControlId = "save-substrate-mix";
export const loadSubstrateMixControlId = "load-substrate-mix";
export const deleteSubstrateMixControlId = (id: Journal.SubstrateMixId) =>
  `delete-substrate-mix-${id}`;

export const operationControlId = (target: OperationTarget) =>
  target.kind === "log"
    ? logOperationControlId(target.plant)
    : editOperationControlId(target.operation.id);
