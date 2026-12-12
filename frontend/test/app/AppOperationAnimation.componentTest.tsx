import * as Journal from "../../src/domain/Journal";
import * as Testing from "@solidjs/testing-library";
import userEvent from "@testing-library/user-event";
import * as Vitest from "vitest";
import { App } from "../../src/app/App";
import type {
  AttentionProjection,
  GetOperationsResult,
  OperationWindow,
  PlantId,
} from "../../src/domain/Journal";
import { parseInstant, parseOperationId } from "../../src/domain/Journal";
import {
  buildJournal,
  buildCareOperation,
  buildFicus,
  noopPhotoClient,
  buildOperationsReadResult,
} from "./JournalTestSupport";

Vitest.afterEach(() => Reflect.deleteProperty(document, "startViewTransition"));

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

Vitest.describe("animating operation changes", () => {
  Vitest.it("should not animate a refresh beneath a newly opened editor", async () => {
    const user = userEvent.setup();
    const startViewTransition = Vitest.vi.fn();
    Object.defineProperty(document, "startViewTransition", {
      configurable: true,
      value: startViewTransition,
    });
    let finishRefresh: (result: GetOperationsResult) => void = () => undefined;
    const refresh = new Promise<GetOperationsResult>((resolve) => {
      finishRefresh = resolve;
    });
    const base = buildJournal({
      getPlantsResults: [{ kind: "read", plants: [buildFicus()] }],
      attentionProjection: unavailableFicusAttention,
      getOperationsByPlantId: { p1: [buildOperationsReadResult()] },
      logOperationResult: { kind: "logged", id: parseOperationId("new") },
    });
    let operationReads = 0;
    const journal = {
      ...base,
      getOperations: (plantId: PlantId, window: OperationWindow) =>
        operationReads++ === 0 ? base.getOperations(plantId, window) : refresh,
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
      Vitest.expect(operationReads).toBe(2);
      Vitest.expect(Testing.screen.queryByRole("dialog")).not.toBeInTheDocument();
    });
    await user.click(Testing.screen.getByRole("button", { name: "Log operation for Fern" }));
    finishRefresh(
      buildOperationsReadResult([
        buildCareOperation({ id: "new", date: "2026-05-05T00:00:00Z", moisture: "wet" }),
      ]),
    );

    await Testing.screen.findByText("5th of May");
    Vitest.expect(
      Testing.screen.getByRole("dialog", { name: "Operation editor" }),
    ).toBeInTheDocument();
    Vitest.expect(startViewTransition).not.toHaveBeenCalled();
  });

  Vitest.it("should not display an obsolete garden transition over the cemetery", async () => {
    const user = userEvent.setup();
    let displayGarden: () => void = () => undefined;
    let finishTransition: () => void = () => undefined;
    const transitionDone = new Promise<void>((resolve) => {
      finishTransition = resolve;
    });
    const startViewTransition = Vitest.vi.fn((update: () => void) => {
      displayGarden = update;
      return { updateCallbackDone: transitionDone };
    });
    Object.defineProperty(document, "startViewTransition", {
      configurable: true,
      value: startViewTransition,
    });
    const base = buildJournal({
      getPlantsResults: [{ kind: "read", plants: [buildFicus()] }],
      attentionProjection: unavailableFicusAttention,
      getOperationsByPlantId: { p1: [buildOperationsReadResult()] },
      logOperationResult: { kind: "logged", id: parseOperationId("new") },
    });
    const journal = {
      ...base,
      getPlants: (status?: "active" | "archived") =>
        status === "archived"
          ? Promise.resolve({ kind: "read" as const, plants: [] })
          : base.getPlants(),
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
      Vitest.expect(startViewTransition).toHaveBeenCalledOnce();
    });
    await user.click(Testing.screen.getByRole("button", { name: /Cemetery.*0 plants/ }));
    displayGarden();
    finishTransition();
    await Testing.screen.findByRole("region", { name: "Cemetery" });

    Vitest.expect(Testing.screen.queryByRole("article", { name: "Fern" })).toBeNull();
    Vitest.expect(Testing.screen.queryByRole("alert")).toBeNull();
  });
});
