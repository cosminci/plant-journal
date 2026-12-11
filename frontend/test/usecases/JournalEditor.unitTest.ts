import { describe, expect, it } from "vitest";
import * as Journal from "../../src/domain/Journal";
import { createJournalEditor } from "../../src/usecases/JournalEditor";

describe("JournalEditor", () => {
  it("should close and reload the garden only after successful plant writes", async () => {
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
    const cases = [
      {
        responses: {
          createPlantResult: { kind: "created", plant },
          editPlantResult: { kind: "edited" },
          archivePlantResult: { kind: "archived" },
        },
        afterWrite: ["close", "reloadGarden"],
      },
      {
        responses: {
          createPlantResult: { kind: "unknownComponent" },
          editPlantResult: { kind: "plantMissing" },
          archivePlantResult: { kind: "alreadyArchived" },
        },
        afterWrite: [],
      },
    ] as const;

    for (const scenario of cases) {
      const refs: Refs = { calls: [] };
      const editor = buildJournalEditor(refs, scenario.responses);

      const createResult = await editor.createPlant(plant.details, () => refs.calls.push("close"));
      const editResult = await editor.editPlant(plant.id, plant.details, () =>
        refs.calls.push("close"),
      );
      const archiveResult = await editor.archivePlant(plant.id, () => refs.calls.push("close"));

      expect({ createResult, editResult, archiveResult }).toEqual({
        createResult: scenario.responses.createPlantResult,
        editResult: scenario.responses.editPlantResult,
        archiveResult: scenario.responses.archivePlantResult,
      });
      expect(refs.calls).toEqual([
        { createPlant: plant.details },
        ...scenario.afterWrite,
        { editPlant: { plant: plant.id, details: plant.details } },
        ...scenario.afterWrite,
        { archivePlant: plant.id },
        ...scenario.afterWrite,
      ]);
    }
  });

  it("should animate newly logged care but refresh edits and deletions without animation", async () => {
    const operation: Journal.Operation = {
      id: Journal.parseOperationId("watering"),
      plant: Journal.parsePlantId("ficus"),
      date: Journal.parseInstant("2026-02-02T10:00:00Z"),
      details: {
        kind: "care",
        actions: new Set(["watered"]),
        pesticides: new Set(),
        moisture: "dry",
        maybeNote: null,
      },
    };
    const { id, plant, date, details } = operation;
    const refs: Refs = { calls: [] };
    const editor = buildJournalEditor(refs, {
      logOperationResult: { kind: "logged", id },
      editOperationResult: { kind: "edited", operation },
      deleteOperationResult: { kind: "deleted" },
    });

    const logResult = await editor.saveOperation({ kind: "log", plant }, details, date, () =>
      refs.calls.push("close"),
    );
    const editResult = await editor.saveOperation({ kind: "edit", operation }, details, date, () =>
      refs.calls.push("close"),
    );
    const deleteResult = await editor.deleteOperation(id, () => refs.calls.push("close"));

    expect({ logResult, editResult, deleteResult }).toEqual({
      logResult: { kind: "logged", id },
      editResult: { kind: "edited", operation },
      deleteResult: { kind: "deleted" },
    });
    expect(refs.calls).toEqual([
      { logOperation: { plant, date, details } },
      "close",
      { reloadView: { animate: true } },
      { editOperation: { operation: id, details } },
      "close",
      { reloadView: { animate: false } },
      { deleteOperation: id },
      "close",
      { reloadView: { animate: false } },
    ]);
  });

  it("should return saved dormancy periods without reloading", async () => {
    const plant = Journal.parsePlantId("ficus");
    const refs: Refs = { calls: [] };
    const editor = buildJournalEditor(refs, {
      editDormancyResult: { kind: "edited", periods: [] },
    });

    const result = await editor.editDormancy(plant, { kind: "start" });

    expect(result).toEqual({ kind: "edited", periods: [] });
    expect(refs.calls).toEqual([{ editDormancy: { plant, edit: { kind: "start" } } }]);
  });

  it("should report a rejected deletion without closing the confirmation or reloading", async () => {
    const operation = Journal.parseOperationId("watering");
    const reason = new Error("offline");
    const refs: Refs = { calls: [] };
    const editor = buildJournalEditor(refs, { deleteOperationResult: Promise.reject(reason) });

    const result = await editor.deleteOperation(operation, () => refs.calls.push("close"));

    expect(result).toEqual({
      kind: "deleteFailed",
      reason: new Error("Port request rejected", { cause: reason }),
    });
    expect(refs.calls).toEqual([{ deleteOperation: operation }]);
  });
});

interface Refs {
  calls: unknown[];
}

function buildJournalEditor(
  refs: Refs,
  {
    createPlantResult = { kind: "createFailed", reason: new Error("unexpected createPlant") },
    archivePlantResult = { kind: "archiveFailed", reason: new Error("unexpected archivePlant") },
    editPlantResult = { kind: "editFailed", reason: new Error("unexpected editPlant") },
    editDormancyResult = { kind: "editFailed", reason: new Error("unexpected editDormancy") },
    logOperationResult = { kind: "loggingFailed", reason: new Error("unexpected logOperation") },
    editOperationResult = { kind: "editFailed", reason: new Error("unexpected editOperation") },
    deleteOperationResult = {
      kind: "deleteFailed",
      reason: new Error("unexpected deleteOperation"),
    },
  }: {
    createPlantResult?: Journal.CreatePlantResult;
    archivePlantResult?: Journal.ArchivePlantResult;
    editPlantResult?: Journal.EditPlantResult;
    editDormancyResult?: Journal.EditDormancyResult;
    logOperationResult?: Journal.LogOperationResult;
    editOperationResult?: Journal.EditOperationResult;
    deleteOperationResult?: Journal.DeleteOperationResult | Promise<Journal.DeleteOperationResult>;
  },
) {
  return createJournalEditor(
    {
      plants: {
        createPlant: (details) => {
          refs.calls.push({ createPlant: details });
          return Promise.resolve(createPlantResult);
        },
        archivePlant: (plant) => {
          refs.calls.push({ archivePlant: plant });
          return Promise.resolve(archivePlantResult);
        },
        editPlant: (plant, details) => {
          refs.calls.push({ editPlant: { plant, details } });
          return Promise.resolve(editPlantResult);
        },
        editDormancy: (plant, edit) => {
          refs.calls.push({ editDormancy: { plant, edit } });
          return Promise.resolve(editDormancyResult);
        },
      },
      operations: {
        logOperation: (plant, date, details) => {
          refs.calls.push({ logOperation: { plant, date, details } });
          return Promise.resolve(logOperationResult);
        },
        editOperation: (operation, details) => {
          refs.calls.push({ editOperation: { operation, details } });
          return Promise.resolve(editOperationResult);
        },
        deleteOperation: (operation) => {
          refs.calls.push({ deleteOperation: operation });
          return Promise.resolve(deleteOperationResult);
        },
      },
    },
    () => {
      refs.calls.push("reloadGarden");
      return Promise.resolve();
    },
    (animate) => {
      refs.calls.push({ reloadView: { animate } });
      return Promise.resolve();
    },
  );
}
