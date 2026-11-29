import type * as Journal from "../domain/Journal";
import type { OperationClient } from "../domain/Operation";
import type { PlantClient } from "../domain/Plant";
import { runPortRequest } from "./PortOutcome";

export type OperationTarget =
  | { readonly kind: "log"; readonly plant: Journal.PlantId }
  | { readonly kind: "edit"; readonly operation: Journal.Operation };

interface JournalWrites {
  readonly plants: Pick<PlantClient, "archivePlant" | "createPlant" | "editPlant" | "editDormancy">;
  readonly operations: Pick<OperationClient, "logOperation" | "editOperation" | "deleteOperation">;
}

export const createJournalCommands = (
  ports: JournalWrites,
  reloadGarden: () => Promise<void>,
  reloadView: (animate: boolean) => Promise<void>,
) => {
  const refreshAfter = async <Result extends { kind: string }>(
    outcome: Promise<Result>,
    success: Result["kind"],
    beforeReload: () => void,
    reload = reloadGarden,
  ): Promise<Result> => {
    const result = await outcome;
    if (result.kind === success) {
      beforeReload();
      await reload();
    }
    return result;
  };

  return {
    archivePlant: (id: Journal.PlantId, beforeReload: () => void) =>
      refreshAfter(
        runPortRequest(() => ports.plants.archivePlant(id), "archiveFailed"),
        "archived",
        beforeReload,
      ),
    createPlant: (details: Journal.NewPlantDetails, beforeReload: () => void) =>
      refreshAfter(
        runPortRequest(() => ports.plants.createPlant(details), "createFailed"),
        "created",
        beforeReload,
      ),
    editPlant: (id: Journal.PlantId, details: Journal.NewPlantDetails, beforeReload: () => void) =>
      refreshAfter(
        runPortRequest(() => ports.plants.editPlant(id, details), "editFailed"),
        "edited",
        beforeReload,
      ),
    editDormancy: (id: Journal.PlantId, edit: Journal.DormancyEdit) =>
      runPortRequest(() => ports.plants.editDormancy(id, edit), "editFailed"),
    saveOperation: (
      target: OperationTarget,
      details: Journal.OperationDetails,
      date: Journal.Instant,
      beforeReload: () => void,
    ) =>
      target.kind === "log"
        ? refreshAfter(
            runPortRequest(
              () => ports.operations.logOperation(target.plant, date, details),
              "loggingFailed",
            ),
            "logged",
            beforeReload,
            () => reloadView(true),
          )
        : refreshAfter(
            runPortRequest(
              () => ports.operations.editOperation(target.operation.id, details),
              "editFailed",
            ),
            "edited",
            beforeReload,
            () => reloadView(false),
          ),
    deleteOperation: (id: Journal.OperationId, beforeReload: () => void) =>
      refreshAfter(
        runPortRequest(() => ports.operations.deleteOperation(id), "deleteFailed"),
        "deleted",
        beforeReload,
        () => reloadView(false),
      ),
  };
};
