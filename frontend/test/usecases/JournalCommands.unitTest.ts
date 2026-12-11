import { describe, expect, it } from "vitest";
import * as Journal from "../../src/domain/Journal";
import { createJournalCommands } from "../../src/usecases/JournalCommands";

describe("JournalCommands", () => {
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
      const commands = buildJournalCommands(refs, scenario.responses);

      const created = await commands.createPlant(plant.details, () => refs.calls.push("close"));
      const edited = await commands.editPlant(plant.id, plant.details, () =>
        refs.calls.push("close"),
      );
      const archived = await commands.archivePlant(plant.id, () => refs.calls.push("close"));

      expect({ created, edited, archived }).toEqual({
        created: scenario.responses.createPlantResult,
        edited: scenario.responses.editPlantResult,
        archived: scenario.responses.archivePlantResult,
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
    const commands = buildJournalCommands(refs, {
      logOperationResult: { kind: "logged", id },
      editOperationResult: { kind: "edited", operation },
      deleteOperationResult: { kind: "deleted" },
    });

    const logged = await commands.saveOperation({ kind: "log", plant }, details, date, () =>
      refs.calls.push("close"),
    );
    const edited = await commands.saveOperation({ kind: "edit", operation }, details, date, () =>
      refs.calls.push("close"),
    );
    const deleted = await commands.deleteOperation(id, () => refs.calls.push("close"));

    expect({ logged, edited, deleted }).toEqual({
      logged: { kind: "logged", id },
      edited: { kind: "edited", operation },
      deleted: { kind: "deleted" },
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
    const commands = buildJournalCommands(refs, {
      editDormancyResult: { kind: "edited", periods: [] },
    });

    const result = await commands.editDormancy(plant, { kind: "start" });

    expect(result).toEqual({ kind: "edited", periods: [] });
    expect(refs.calls).toEqual([{ editDormancy: { plant, edit: { kind: "start" } } }]);
  });

  it("should report a rejected deletion without closing the confirmation or reloading", async () => {
    const operation = Journal.parseOperationId("watering");
    const reason = new Error("offline");
    const refs: Refs = { calls: [] };
    const commands = buildJournalCommands(refs, { deleteOperationResult: Promise.reject(reason) });

    const result = await commands.deleteOperation(operation, () => refs.calls.push("close"));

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

function buildJournalCommands(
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
  return createJournalCommands(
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
