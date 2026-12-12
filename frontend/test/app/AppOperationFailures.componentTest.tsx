import * as Journal from "../../src/domain/Journal";
import * as Testing from "@solidjs/testing-library";
import userEvent from "@testing-library/user-event";
import * as Vitest from "vitest";
import { App } from "../../src/app/App";
import { parseInstant, parseOperationId } from "../../src/domain/Journal";
import type {
  AttentionProjection,
  GetOperationsResult,
  GetPlantsResult,
  OperationWindow,
  PlantId,
  PlantStatus,
} from "../../src/domain/Journal";
import {
  buildJournal,
  buildCareOperation,
  buildFicus,
  noopPhotoClient,
  buildOperationsReadResult,
  buildRepotOperation,
} from "./JournalTestSupport";

const unavailableFicusAttention: AttentionProjection = {
  measuredAt: parseInstant("2026-01-01T00:00:00Z"),
  plants: [
    {
      plant: buildFicus().id,
      watering: {
        kind: "unavailable" as const,
        sampleCount: Journal.parseNonNegativeInt(0),
        maybeElapsed: null,
      },
    },
  ],
};

Vitest.afterEach(() => Reflect.deleteProperty(document, "startViewTransition"));

Vitest.describe("operation failures", () => {
  Vitest.it("should report a log failure without showing its reason", async () => {
    const user = userEvent.setup();
    const cases = [
      {
        makeJournal: () =>
          buildJournal({
            getPlantsResults: [{ kind: "read", plants: [buildFicus()] }],
            attentionProjection: unavailableFicusAttention,
            getOperationsByPlantId: { p1: [buildOperationsReadResult()] },
            logOperationResult: {
              kind: "loggingFailed" as const,
              reason: new Error("private details"),
            },
          }),
      },
      {
        makeJournal: () => ({
          ...buildJournal({
            getPlantsResults: [{ kind: "read", plants: [buildFicus()] }],
            attentionProjection: unavailableFicusAttention,
            getOperationsByPlantId: { p1: [buildOperationsReadResult()] },
          }),
          logOperation: () => Promise.reject(new Error("private details")),
        }),
      },
    ];
    for (const { makeJournal } of cases) {
      const journal = makeJournal();
      const view = Testing.render(() => (
        <App
          plants={journal}
          operations={journal}
          attention={journal}
          substrates={journal}
          pesticideCatalog={journal}
          photos={noopPhotoClient}
        />
      ));
      await Testing.screen.findByRole("article", { name: "Fern" });

      await user.click(Testing.screen.getByRole("button", { name: "Log operation for Fern" }));
      await user.click(Testing.screen.getByRole("button", { name: "Save operation" }));

      const alert = await Testing.screen.findByRole("alert");

      Vitest.expect(alert).toHaveTextContent("The operation could not be saved.");
      Vitest.expect(Testing.screen.queryByText("private details")).toBeNull();
      view.unmount();
    }
  });

  Vitest.it(
    "should reject a new operation when its plant was archived while the form was open",
    async () => {
      const user = userEvent.setup();
      const journal = buildJournal({
        getPlantsResults: [{ kind: "read", plants: [buildFicus()] }],
        attentionProjection: unavailableFicusAttention,
        getOperationsByPlantId: { p1: [buildOperationsReadResult()] },
        logOperationResult: { kind: "plantArchived" },
      });
      Testing.render(() => (
        <App
          plants={journal}
          operations={journal}
          attention={journal}
          substrates={journal}
          pesticideCatalog={journal}
          photos={noopPhotoClient}
        />
      ));
      await Testing.screen.findByRole("button", { name: "Log operation for Fern" });

      await user.click(Testing.screen.getByRole("button", { name: "Log operation for Fern" }));
      await user.click(Testing.screen.getByRole("button", { name: "Save operation" }));

      const alert = await Testing.screen.findByRole("alert");
      const editor = Testing.screen.getByRole("dialog", { name: "Operation editor" });

      Vitest.expect(alert).toHaveTextContent(
        "This plant is archived; new operations cannot be added.",
      );
      Vitest.expect(editor).toBeInTheDocument();
    },
  );

  Vitest.it("should report when the journal cannot refresh after saving", async () => {
    const user = userEvent.setup();
    const base = buildJournal({
      getPlantsResults: [{ kind: "read", plants: [buildFicus()] }],
      attentionProjection: unavailableFicusAttention,
      getOperationsByPlantId: { p1: [buildOperationsReadResult()] },
      logOperationResult: { kind: "logged", id: parseOperationId("new") },
    });
    let plantReads = 0;
    const journal = {
      ...base,
      getPlants: () =>
        plantReads++ === 0 ? base.getPlants() : Promise.reject(new Error("private details")),
    };
    Testing.render(() => (
      <App
        plants={journal}
        operations={journal}
        attention={journal}
        substrates={journal}
        pesticideCatalog={journal}
        photos={noopPhotoClient}
      />
    ));
    await Testing.screen.findByRole("article", { name: "Fern" });

    await user.click(Testing.screen.getByRole("button", { name: "Log operation for Fern" }));
    await user.click(Testing.screen.getByRole("button", { name: "Save operation" }));

    const alert = await Testing.screen.findByRole("alert");

    Vitest.expect(alert).toHaveTextContent("The journal could not be loaded.");
    Vitest.expect(Testing.screen.queryByText("private details")).not.toBeInTheDocument();
    Vitest.expect(Testing.screen.queryByRole("dialog")).not.toBeInTheDocument();
  });

  Vitest.it("should report an edit failure without showing its reason", async () => {
    const user = userEvent.setup();
    const existing = buildRepotOperation("o1", "2026-03-03T00:00:00Z");
    const cases = [
      {
        result: { kind: "operationMissing" as const },
        message: "This operation no longer exists.",
      },
      {
        result: { kind: "operationTypeMismatch" as const },
        message: "The operation type cannot be changed.",
      },
      {
        result: { kind: "editFailed" as const, reason: new Error("private details") },
        message: "The operation could not be saved.",
      },
    ];
    for (const { result, message } of cases) {
      const journal = buildJournal({
        getPlantsResults: [{ kind: "read", plants: [buildFicus()] }],
        attentionProjection: unavailableFicusAttention,
        getOperationsByPlantId: { p1: [buildOperationsReadResult([existing])] },
        editOperationResult: result,
      });
      const view = Testing.render(() => (
        <App
          plants={journal}
          operations={journal}
          attention={journal}
          substrates={journal}
          pesticideCatalog={journal}
          photos={noopPhotoClient}
        />
      ));
      await Testing.screen.findByText("3rd of March");

      await user.click(
        Testing.screen.getByRole("button", {
          name: "Edit recent repot operation 1 from 3rd of March",
        }),
      );
      await user.click(Testing.screen.getByRole("button", { name: "Save operation" }));

      const alert = await Testing.screen.findByRole("alert");

      Vitest.expect(alert).toHaveTextContent(message);
      Vitest.expect(Testing.screen.queryByText("private details")).toBeNull();
      view.unmount();
    }
  });

  Vitest.it("should report when the journal cannot refresh after editing", async () => {
    const user = userEvent.setup();
    const existing = buildRepotOperation("o1", "2026-03-03T00:00:00Z");
    const base = buildJournal({
      getPlantsResults: [{ kind: "read", plants: [buildFicus()] }],
      attentionProjection: unavailableFicusAttention,
      getOperationsByPlantId: {
        p1: [buildOperationsReadResult([existing]), buildOperationsReadResult([existing])],
      },
      editOperationResult: { kind: "edited", operation: existing },
    });
    let plantReads = 0;
    const journal = {
      ...base,
      getPlants: () =>
        plantReads++ === 0 ? base.getPlants() : Promise.reject(new Error("offline")),
    };
    Testing.render(() => (
      <App
        plants={journal}
        operations={journal}
        attention={journal}
        substrates={journal}
        pesticideCatalog={journal}
        photos={noopPhotoClient}
      />
    ));
    await Testing.screen.findByText("3rd of March");

    await user.click(
      Testing.screen.getByRole("button", {
        name: "Edit recent repot operation 1 from 3rd of March",
      }),
    );
    await user.click(Testing.screen.getByRole("button", { name: "Save operation" }));

    const alert = await Testing.screen.findByRole("alert");

    Vitest.expect(alert).toHaveTextContent("The journal could not be loaded.");
    Vitest.expect(Testing.screen.queryByRole("dialog")).not.toBeInTheDocument();
  });

  Vitest.it(
    "should ignore a stale post-edit refresh failure after leaving the garden",
    async () => {
      const user = userEvent.setup();
      let rejectGarden: (reason: Error) => void = () => undefined;
      const pendingGarden = new Promise<GetPlantsResult>((_resolve, reject) => {
        rejectGarden = reject;
      });
      const existing = buildRepotOperation("o1", "2026-03-03T00:00:00Z");
      const base = buildJournal({
        getPlantsResults: [{ kind: "read", plants: [buildFicus()] }],
        attentionProjection: unavailableFicusAttention,
        getOperationsByPlantId: { p1: [buildOperationsReadResult([existing])] },
        editOperationResult: { kind: "edited", operation: existing },
      });
      let gardenReads = 0;
      const journal = {
        ...base,
        getPlants: (status?: PlantStatus) =>
          status === "archived"
            ? Promise.resolve({ kind: "read" as const, plants: [] })
            : gardenReads++ === 0
              ? base.getPlants()
              : pendingGarden,
      };
      Testing.render(() => (
        <App
          plants={journal}
          operations={journal}
          attention={journal}
          substrates={journal}
          pesticideCatalog={journal}
          photos={noopPhotoClient}
        />
      ));
      await Testing.screen.findByText("3rd of March");

      await user.click(
        Testing.screen.getByRole("button", {
          name: "Edit recent repot operation 1 from 3rd of March",
        }),
      );
      await user.click(Testing.screen.getByRole("button", { name: "Save operation" }));
      await Testing.waitFor(() => {
        Vitest.expect(gardenReads).toBe(2);
      });

      await user.click(Testing.screen.getByRole("button", { name: /Cemetery.*0 plants/ }));
      await Testing.screen.findByRole("region", { name: "Cemetery" });
      rejectGarden(new Error("stale refresh"));
      await pendingGarden.catch(() => undefined);
      await Promise.resolve();

      Vitest.expect(Testing.screen.getByRole("region", { name: "Cemetery" })).toBeInTheDocument();
      Vitest.expect(Testing.screen.queryByRole("alert")).toBeNull();
    },
  );

  Vitest.it("should report a delete failure without showing its reason", async () => {
    const user = userEvent.setup();
    const existing = buildCareOperation({
      id: "o1",
      date: "2026-03-03T00:00:00Z",
      moisture: "wet",
    });
    const openDeleteConfirmation = async () => {
      await user.click(
        Testing.screen.getByRole("button", {
          name: "Edit recent care operation 1 from 3rd of March",
        }),
      );
      await user.click(Testing.screen.getByRole("button", { name: "Delete" }));
      const warning = Testing.screen.getByRole("alertdialog");
      await user.click(Testing.within(warning).getByRole("button", { name: "Delete permanently" }));
    };
    const cases = [
      {
        makeJournal: () =>
          buildJournal({
            getPlantsResults: [{ kind: "read", plants: [buildFicus()] }],
            attentionProjection: unavailableFicusAttention,
            getOperationsByPlantId: { p1: [buildOperationsReadResult([existing])] },
            deleteOperationResult: { kind: "operationMissing" as const },
          }),
        message: "This operation no longer exists.",
      },
      {
        makeJournal: () =>
          buildJournal({
            getPlantsResults: [{ kind: "read", plants: [buildFicus()] }],
            attentionProjection: unavailableFicusAttention,
            getOperationsByPlantId: { p1: [buildOperationsReadResult([existing])] },
            deleteOperationResult: { kind: "cannotDeleteLatestRepot" as const },
          }),
        message: "This is the plant's current repot and cannot be deleted.",
      },
      {
        makeJournal: () =>
          buildJournal({
            getPlantsResults: [{ kind: "read", plants: [buildFicus()] }],
            attentionProjection: unavailableFicusAttention,
            getOperationsByPlantId: { p1: [buildOperationsReadResult([existing])] },
            deleteOperationResult: {
              kind: "deleteFailed" as const,
              reason: new Error("private details"),
            },
          }),
        message: "The operation could not be deleted.",
      },
      {
        makeJournal: () => ({
          ...buildJournal({
            getPlantsResults: [{ kind: "read", plants: [buildFicus()] }],
            attentionProjection: unavailableFicusAttention,
            getOperationsByPlantId: { p1: [buildOperationsReadResult([existing])] },
          }),
          deleteOperation: () => Promise.reject(new Error("private details")),
        }),
        message: "The operation could not be deleted.",
      },
    ];
    for (const { makeJournal, message } of cases) {
      const journal = makeJournal();
      const view = Testing.render(() => (
        <App
          plants={journal}
          operations={journal}
          attention={journal}
          substrates={journal}
          pesticideCatalog={journal}
          photos={noopPhotoClient}
        />
      ));
      await Testing.screen.findByText("3rd of March");

      await openDeleteConfirmation();

      const alert = await Testing.screen.findByRole("alert");

      Vitest.expect(alert).toHaveTextContent(message);
      Vitest.expect(
        Testing.screen.getByRole("dialog", { name: "Operation editor" }),
      ).toBeInTheDocument();
      Vitest.expect(Testing.screen.queryByText("private details")).toBeNull();
      view.unmount();
    }
  });

  Vitest.it("should report when the journal cannot refresh after deleting", async () => {
    const user = userEvent.setup();
    const existing = buildCareOperation({
      id: "o1",
      date: "2026-03-03T00:00:00Z",
      moisture: "wet",
    });
    const base = buildJournal({
      getPlantsResults: [{ kind: "read", plants: [buildFicus()] }],
      attentionProjection: unavailableFicusAttention,
      getOperationsByPlantId: { p1: [buildOperationsReadResult([existing])] },
      deleteOperationResult: { kind: "deleted" },
    });
    let gardenReads = 0;
    const journal = {
      ...base,
      getPlants: (status?: string) =>
        status === "archived"
          ? Promise.resolve({ kind: "read" as const, plants: [] })
          : gardenReads++ === 0
            ? base.getPlants()
            : Promise.reject(new Error("private details")),
    };
    Testing.render(() => (
      <App
        plants={journal}
        operations={journal}
        attention={journal}
        substrates={journal}
        pesticideCatalog={journal}
        photos={noopPhotoClient}
      />
    ));
    await Testing.screen.findByText("3rd of March");

    await user.click(
      Testing.screen.getByRole("button", {
        name: "Edit recent care operation 1 from 3rd of March",
      }),
    );
    await user.click(Testing.screen.getByRole("button", { name: "Delete" }));
    const warning = Testing.screen.getByRole("alertdialog");
    await user.click(Testing.within(warning).getByRole("button", { name: "Delete permanently" }));

    const alert = await Testing.screen.findByRole("alert");

    Vitest.expect(alert).toHaveTextContent("The journal could not be loaded.");
    Vitest.expect(Testing.screen.queryByText("private details")).not.toBeInTheDocument();
    Vitest.expect(Testing.screen.queryByRole("dialog")).not.toBeInTheDocument();
  });

  Vitest.it(
    "should ignore obsolete garden list and operation responses during cemetery browsing",
    async () => {
      const user = userEvent.setup();
      let finishPlants: (result: GetPlantsResult) => void = () => undefined;
      const pendingPlants = new Promise<GetPlantsResult>((resolve) => {
        finishPlants = resolve;
      });
      let finishOperations: (result: GetOperationsResult) => void = () => undefined;
      const pendingOperations = new Promise<GetOperationsResult>((resolve) => {
        finishOperations = resolve;
      });
      const base = buildJournal({
        getPlantsResults: [{ kind: "read", plants: [buildFicus()] }],
        attentionProjection: unavailableFicusAttention,
        getOperationsByPlantId: { p1: [buildOperationsReadResult()] },
      });
      let gardenReads = 0;
      let operationReads = 0;
      const journal = {
        ...base,
        getPlants: (status?: PlantStatus) =>
          status === "archived"
            ? Promise.resolve({ kind: "read" as const, plants: [] })
            : gardenReads++ === 1
              ? pendingPlants
              : base.getPlants(),
        getOperations: (id: PlantId, window: OperationWindow) =>
          operationReads++ === 1 ? pendingOperations : base.getOperations(id, window),
        logOperation: () =>
          Promise.resolve({ kind: "logged" as const, id: parseOperationId("new") }),
      };
      Testing.render(() => (
        <App
          plants={journal}
          operations={journal}
          attention={journal}
          substrates={journal}
          pesticideCatalog={journal}
          photos={noopPhotoClient}
        />
      ));
      await Testing.screen.findByRole("article", { name: "Fern" });

      await user.click(Testing.screen.getByRole("button", { name: "Log operation for Fern" }));
      await user.click(Testing.screen.getByRole("button", { name: "Save operation" }));
      await Testing.waitFor(() => {
        Vitest.expect(gardenReads).toBe(2);
      });
      await user.click(Testing.screen.getByRole("button", { name: /Cemetery.*0 plants/ }));
      finishPlants({ kind: "read", plants: [buildFicus()] });
      await pendingPlants;
      await user.click(Testing.screen.getByRole("button", { name: /Garden.*1 plant/ }));
      await user.click(Testing.screen.getByRole("button", { name: "Log operation for Fern" }));
      await user.click(Testing.screen.getByRole("button", { name: "Save operation" }));
      await Testing.waitFor(() => {
        Vitest.expect(operationReads).toBe(2);
      });
      await user.click(Testing.screen.getByRole("button", { name: /Cemetery.*0 plants/ }));
      finishOperations(buildOperationsReadResult());
      await pendingOperations;
      await Promise.resolve();

      Vitest.expect(Testing.screen.getByRole("region", { name: "Cemetery" })).toBeInTheDocument();
      Vitest.expect(Testing.screen.queryByRole("alert")).toBeNull();
    },
  );

  Vitest.it.each([true, false])("should preserve the new form (%s)", async (saved) => {
    const user = userEvent.setup();
    const startViewTransition = Vitest.vi.fn();
    Object.defineProperty(document, "startViewTransition", {
      configurable: true,
      value: startViewTransition,
    });
    let finishSaving: (result: Journal.LogOperationResult) => void = () => undefined;
    const saving = new Promise<Journal.LogOperationResult>((resolve) => {
      finishSaving = resolve;
    });
    const base = buildJournal({
      getPlantsResults: [{ kind: "read", plants: [buildFicus()] }],
      attentionProjection: unavailableFicusAttention,
      getOperationsByPlantId: { p1: [buildOperationsReadResult()] },
    });
    let plantReads = 0;
    const journal = {
      ...base,
      getPlants: () => {
        plantReads++;
        return base.getPlants();
      },
      logOperation: () => saving,
    };
    Testing.render(() => (
      <App
        plants={journal}
        operations={journal}
        attention={journal}
        substrates={journal}
        pesticideCatalog={journal}
        photos={noopPhotoClient}
      />
    ));
    await Testing.screen.findByRole("article", { name: "Fern" });

    await user.click(Testing.screen.getByRole("button", { name: "Log operation for Fern" }));
    await user.click(Testing.screen.getByRole("button", { name: "Save operation" }));
    await user.keyboard("{Escape}");
    await user.click(Testing.screen.getByRole("button", { name: "Log operation for Fern" }));
    finishSaving(
      saved
        ? { kind: "logged", id: parseOperationId("new") }
        : { kind: "loggingFailed", reason: new Error("offline") },
    );
    await new Promise((resolve) => setTimeout(resolve, 0));

    const editor = await Testing.screen.findByRole("dialog", { name: "Operation editor" });
    await Testing.waitFor(() => {
      Vitest.expect(plantReads).toBe(saved ? 2 : 1);
    });

    Vitest.expect(editor).toBeInTheDocument();
    Vitest.expect(Testing.within(editor).queryByRole("alert")).toBeNull();
    Vitest.expect(startViewTransition).not.toHaveBeenCalled();
  });

  Vitest.it(
    "should ignore a stale post-save refresh failure after leaving the garden",
    async () => {
      const user = userEvent.setup();
      let rejectGarden: (reason: Error) => void = () => undefined;
      const pendingGarden = new Promise<GetPlantsResult>((_resolve, reject) => {
        rejectGarden = reject;
      });
      const base = buildJournal({
        getPlantsResults: [{ kind: "read", plants: [buildFicus()] }],
        attentionProjection: unavailableFicusAttention,
        getOperationsByPlantId: { p1: [buildOperationsReadResult()] },
        logOperationResult: { kind: "logged", id: parseOperationId("new") },
      });
      let gardenReads = 0;
      const journal = {
        ...base,
        getPlants: (status?: PlantStatus) =>
          status === "archived"
            ? Promise.resolve({ kind: "read" as const, plants: [] })
            : gardenReads++ === 0
              ? base.getPlants()
              : pendingGarden,
      };
      Testing.render(() => (
        <App
          plants={journal}
          operations={journal}
          attention={journal}
          substrates={journal}
          pesticideCatalog={journal}
          photos={noopPhotoClient}
        />
      ));
      await Testing.screen.findByRole("article", { name: "Fern" });

      await user.click(Testing.screen.getByRole("button", { name: "Log operation for Fern" }));
      await user.click(Testing.screen.getByRole("button", { name: "Save operation" }));
      await Testing.waitFor(() => {
        Vitest.expect(gardenReads).toBe(2);
      });

      await user.click(Testing.screen.getByRole("button", { name: /Cemetery.*0 plants/ }));
      await Testing.screen.findByRole("region", { name: "Cemetery" });
      rejectGarden(new Error("stale refresh"));
      await pendingGarden.catch(() => undefined);
      await Promise.resolve();

      Vitest.expect(Testing.screen.getByRole("region", { name: "Cemetery" })).toBeInTheDocument();
      Vitest.expect(Testing.screen.queryByRole("alert")).toBeNull();
    },
  );
});
