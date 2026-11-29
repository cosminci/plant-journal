import { describe, expect, it, vi } from "vitest";
import { createJournalCommands } from "../../src/usecases/JournalCommands";
import { buildCareOperation, buildFicus } from "../app/JournalTestSupport";

const plant = buildFicus();
const operation = buildCareOperation({ id: "o1", date: plant.registeredAt, moisture: "dry" });
const reason = new Error("offline");
const buildCommandsTestHarness = (success = true) => {
  const steps: string[] = [];
  const recordStep = (step: string) => {
    steps.push(step);
    return Promise.resolve();
  };
  const stubWriteResult = <A>(result: A) => vi.fn(() => recordStep("port").then(() => result));
  const writes = {
    archivePlant: stubWriteResult({ kind: success ? "archived" : "alreadyArchived" } as const),
    createPlant: stubWriteResult(
      success ? ({ kind: "created", plant } as const) : ({ kind: "unknownComponent" } as const),
    ),
    editPlant: stubWriteResult({ kind: success ? "edited" : "plantMissing" } as const),
    editDormancy: stubWriteResult({ kind: "edited", periods: [] } as const),
    logOperation: stubWriteResult({ kind: "logged", id: operation.id } as const),
    editOperation: stubWriteResult({ kind: "edited", operation } as const),
    deleteOperation: stubWriteResult({ kind: "deleted" } as const),
  };
  const commands = createJournalCommands(
    { plants: writes, operations: writes },
    () => recordStep("garden"),
    (animate) => recordStep(`view:${String(animate)}`),
  );
  const before = () => {
    steps.push("close");
  };
  return { commands, writes, before, steps };
};

describe("JournalCommands", () => {
  it.each([true, false])(
    "should refresh only after a successful plant write (%s)",
    async (success) => {
      const { commands, writes, before, steps } = buildCommandsTestHarness(success);

      const results = [
        await commands.archivePlant(plant.id, before),
        await commands.createPlant(plant.details, before),
        await commands.editPlant(plant.id, plant.details, before),
      ];

      expect(results).toEqual(
        success
          ? [{ kind: "archived" }, { kind: "created", plant }, { kind: "edited" }]
          : [{ kind: "alreadyArchived" }, { kind: "unknownComponent" }, { kind: "plantMissing" }],
      );
      expect(writes.archivePlant).toHaveBeenCalledExactlyOnceWith(plant.id);
      expect(writes.createPlant).toHaveBeenCalledExactlyOnceWith(plant.details);
      expect(writes.editPlant).toHaveBeenCalledExactlyOnceWith(plant.id, plant.details);
      expect(steps).toEqual(
        Array.from({ length: 3 }, () => (success ? ["port", "close", "garden"] : ["port"])).flat(),
      );
    },
  );

  it("should refresh the view after logging, editing, and deleting", async () => {
    const { commands, writes, before, steps } = buildCommandsTestHarness();
    const { id, date, details } = operation;

    const logged = await commands.saveOperation(
      { kind: "log", plant: plant.id },
      details,
      date,
      before,
    );
    const edited = await commands.saveOperation({ kind: "edit", operation }, details, date, before);
    const deleted = await commands.deleteOperation(id, before);

    expect([logged, edited, deleted]).toEqual([
      { kind: "logged", id },
      { kind: "edited", operation },
      { kind: "deleted" },
    ]);
    expect(writes.logOperation).toHaveBeenCalledExactlyOnceWith(plant.id, date, details);
    expect(writes.editOperation).toHaveBeenCalledExactlyOnceWith(id, details);
    expect(writes.deleteOperation).toHaveBeenCalledExactlyOnceWith(id);
    expect(steps).toEqual([
      "port",
      "close",
      "view:true",
      "port",
      "close",
      "view:false",
      "port",
      "close",
      "view:false",
    ]);
  });

  it("should save dormancy without reloading and normalize a rejected delete", async () => {
    const { commands, writes, before, steps } = buildCommandsTestHarness();
    writes.deleteOperation.mockRejectedValueOnce(reason);

    const dormancy = await commands.editDormancy(plant.id, { kind: "start" });
    const deleted = await commands.deleteOperation(operation.id, before);

    expect(dormancy).toEqual({ kind: "edited", periods: [] });
    expect(writes.editDormancy).toHaveBeenCalledExactlyOnceWith(plant.id, { kind: "start" });
    expect(deleted).toEqual({
      kind: "deleteFailed",
      reason: new Error("Port request rejected", { cause: reason }),
    });
    expect(steps).toEqual(["port"]);
  });
});
