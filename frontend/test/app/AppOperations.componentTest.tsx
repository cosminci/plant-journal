import * as Testing from "@solidjs/testing-library";
import userEvent from "@testing-library/user-event";
import * as Vitest from "vitest";
import { App } from "../../src/app/App";
import * as Journal from "../../src/domain/Journal";
import * as JournalFixtures from "./JournalTestSupport";

Vitest.afterEach(() => Reflect.deleteProperty(document, "startViewTransition"));

const perliteId = Journal.parseSubstrateComponentId("00000000-0000-4000-8000-000000000003");

const unavailableFicusAttention: Journal.AttentionProjection = {
  measuredAt: Journal.parseInstant("2026-01-01T00:00:00Z"),
  plants: [
    {
      plant: JournalFixtures.buildFicus().id,
      watering: {
        kind: "unavailable",
        sampleCount: Journal.parseNonNegativeInt(0),
        maybeElapsed: null,
      },
    },
  ],
};

Vitest.describe("changing the journal", () => {
  Vitest.it(
    "should archive a plant and refresh both populations without guessing counts",
    async () => {
      const user = userEvent.setup();
      const activePlant = JournalFixtures.buildFicus();
      const statuses: (Journal.PlantStatus | undefined)[] = [];
      let countReads = 0;
      const archivePlant = Vitest.vi.fn(() => Promise.resolve({ kind: "archived" as const }));
      const base = JournalFixtures.buildJournal({
        attentionProjection: unavailableFicusAttention,
        getPlantsResults: [
          { kind: "read", plants: [activePlant] },
          { kind: "read", plants: [] },
        ],
        getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
      });
      const journal = {
        ...base,
        getPlants: (status?: Journal.PlantStatus) => {
          statuses.push(status);
          return base.getPlants(status);
        },
        getArchivedCount: () =>
          Promise.resolve({
            kind: "read" as const,
            count: Journal.parseNonNegativeInt(countReads++),
          }),
        archivePlant,
      };
      Testing.render(() => (
        <App
          plants={journal}
          operations={journal}
          attention={journal}
          substrates={journal}
          pesticideCatalog={journal}
          photos={JournalFixtures.noopPhotoClient}
        />
      ));
      await user.click(await Testing.screen.findByRole("button", { name: "Edit Fern" }));
      const archiveControl = Testing.screen.getByRole("button", { name: "Move to cemetery" });

      await user.click(archiveControl);
      const warning = Testing.screen.getByRole("alertdialog");
      await user.click(Testing.within(warning).getByRole("button", { name: "Move to cemetery" }));
      const garden = await Testing.screen.findByRole("button", { name: /Garden.*0 plants/ });
      await Testing.waitFor(() => {
        Vitest.expect(garden).toHaveFocus();
      });
      const gardenFocused = document.activeElement === garden;
      const cemetery = Testing.screen.getByRole("button", { name: /Cemetery.*1 plant/ });
      const gardenCard = Testing.screen.queryByRole("article", { name: "Fern" });

      Vitest.expect(warning).toHaveTextContent("cannot be undone");
      Vitest.expect(gardenFocused).toBe(true);
      Vitest.expect(cemetery).toBeInTheDocument();
      Vitest.expect(gardenCard).toBeNull();
      Vitest.expect(statuses).toEqual([undefined, undefined]);
      Vitest.expect(countReads).toBe(2);
      Vitest.expect(archivePlant).toHaveBeenCalledWith(activePlant.id);
    },
  );

  Vitest.it("should cancel archiving and restore focus without writing", async () => {
    const user = userEvent.setup();
    const archivePlant = Vitest.vi.fn(() => Promise.resolve({ kind: "archived" as const }));
    const journal = {
      ...JournalFixtures.buildJournal({
        getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
        attentionProjection: unavailableFicusAttention,
        getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
      }),
      archivePlant,
    };
    Testing.render(() => (
      <App
        plants={journal}
        operations={journal}
        attention={journal}
        substrates={journal}
        pesticideCatalog={journal}
        photos={JournalFixtures.noopPhotoClient}
      />
    ));
    await user.click(await Testing.screen.findByRole("button", { name: "Edit Fern" }));
    const archiveControl = Testing.screen.getByRole("button", { name: "Move to cemetery" });
    await user.click(archiveControl);
    const warning = Testing.screen.getByRole("alertdialog");
    const warningText = warning.textContent;
    await user.click(Testing.within(warning).getByRole("button", { name: "Cancel" }));

    Vitest.expect(warningText).toContain("cannot be undone");
    Vitest.expect(archivePlant).not.toHaveBeenCalled();
    Vitest.expect(archiveControl).toHaveFocus();
    Vitest.expect(Testing.screen.getByRole("article", { name: "Fern" })).toBeInTheDocument();
    Vitest.expect(Testing.screen.queryByRole("alertdialog")).toBeNull();
  });

  Vitest.it(
    "should delete a care operation, close the editor, and refresh its history",
    async () => {
      const user = userEvent.setup();
      const existing = JournalFixtures.buildCareOperation({
        id: "o1",
        date: "2026-03-03T00:00:00Z",
        moisture: "wet",
      });
      const deletedOperationIds: Journal.OperationId[] = [];
      const journal = JournalFixtures.buildJournal({
        getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
        attentionProjection: unavailableFicusAttention,
        getOperationsByPlantId: {
          p1: [
            JournalFixtures.buildOperationsReadResult([existing]),
            JournalFixtures.buildOperationsReadResult([]),
          ],
        },
        deleteOperationResult: { kind: "deleted" },
        deletedOperationIds,
      });
      Testing.render(() => (
        <App
          plants={journal}
          operations={journal}
          attention={journal}
          substrates={journal}
          pesticideCatalog={journal}
          photos={JournalFixtures.noopPhotoClient}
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

      await Testing.waitFor(() => {
        Vitest.expect(Testing.screen.queryByText("3rd of March")).not.toBeInTheDocument();
      });

      Vitest.expect(deletedOperationIds).toEqual([Journal.parseOperationId("o1")]);
      Vitest.expect(Testing.screen.queryByRole("dialog", { name: "Operation editor" })).toBeNull();
      Vitest.expect(Testing.screen.queryByRole("alertdialog")).toBeNull();
      // The deleted operation's edit control is gone, so focus lands on the plant's log button
      // rather than dropping to the document.
      await Testing.waitFor(() => {
        Vitest.expect(
          Testing.screen.getByRole("button", { name: "Log operation for Fern" }),
        ).toHaveFocus();
      });
    },
  );

  Vitest.it("should cancel deleting an operation and restore focus without writing", async () => {
    const user = userEvent.setup();
    const existing = JournalFixtures.buildRepotOperation("o1", "2026-03-03T00:00:00Z");
    const deleteOperation = Vitest.vi.fn(() => Promise.resolve({ kind: "deleted" as const }));
    const journal = {
      ...JournalFixtures.buildJournal({
        getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
        attentionProjection: unavailableFicusAttention,
        getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult([existing])] },
      }),
      deleteOperation,
    };
    Testing.render(() => (
      <App
        plants={journal}
        operations={journal}
        attention={journal}
        substrates={journal}
        pesticideCatalog={journal}
        photos={JournalFixtures.noopPhotoClient}
      />
    ));
    await Testing.screen.findByText("3rd of March");

    await user.click(
      Testing.screen.getByRole("button", {
        name: "Edit recent repot operation 1 from 3rd of March",
      }),
    );
    const deleteControl = Testing.screen.getByRole("button", { name: "Delete" });
    await user.click(deleteControl);
    const warning = Testing.screen.getByRole("alertdialog");
    const warningText = warning.textContent;
    await user.click(Testing.within(warning).getByRole("button", { name: "Cancel" }));

    Vitest.expect(warningText).toContain("cannot be undone");
    Vitest.expect(deleteOperation).not.toHaveBeenCalled();
    await Testing.waitFor(() => {
      Vitest.expect(deleteControl).toHaveFocus();
    });
    Vitest.expect(
      Testing.screen.getByRole("dialog", { name: "Operation editor" }),
    ).toBeInTheDocument();
    Vitest.expect(Testing.screen.queryByRole("alertdialog")).toBeNull();
  });

  Vitest.it(
    "should dismiss only the delete confirmation, not the operation editor, on Escape",
    async () => {
      const user = userEvent.setup();
      const existing = JournalFixtures.buildCareOperation({
        id: "o1",
        date: "2026-03-03T00:00:00Z",
        moisture: "wet",
      });
      const deleteOperation = Vitest.vi.fn(() => Promise.resolve({ kind: "deleted" as const }));
      const journal = {
        ...JournalFixtures.buildJournal({
          getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
          attentionProjection: unavailableFicusAttention,
          getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult([existing])] },
        }),
        deleteOperation,
      };
      Testing.render(() => (
        <App
          plants={journal}
          operations={journal}
          attention={journal}
          substrates={journal}
          pesticideCatalog={journal}
          photos={JournalFixtures.noopPhotoClient}
        />
      ));
      await Testing.screen.findByText("3rd of March");

      await user.click(
        Testing.screen.getByRole("button", {
          name: "Edit recent care operation 1 from 3rd of March",
        }),
      );
      await user.click(Testing.screen.getByRole("button", { name: "Delete" }));
      const editor = Testing.screen.getByRole("dialog", { name: "Operation editor" });
      Vitest.expect(editor).toHaveProperty("inert", true);
      await user.keyboard("{Escape}");
      Vitest.expect(editor).toHaveProperty("inert", false);

      Vitest.expect(
        Testing.screen.getByRole("dialog", { name: "Operation editor" }),
      ).toBeInTheDocument();
      Vitest.expect(Testing.screen.queryByRole("alertdialog")).toBeNull();
      Vitest.expect(deleteOperation).not.toHaveBeenCalled();
    },
  );

  Vitest.it("should delete an operation while viewing the cemetery", async () => {
    const user = userEvent.setup();
    const archivedPlant = {
      ...JournalFixtures.buildFicus(),
      details: { ...JournalFixtures.buildFicus().details, status: "archived" as const },
    };
    const existing = JournalFixtures.buildCareOperation({
      id: "o1",
      date: "2026-03-03T00:00:00Z",
      moisture: "wet",
    });
    const deletedOperationIds: Journal.OperationId[] = [];
    const journal = {
      ...JournalFixtures.buildJournal({
        getPlantsResults: [
          { kind: "read", plants: [] },
          { kind: "read", plants: [archivedPlant] },
        ],
        getOperationsByPlantId: {
          p1: [
            JournalFixtures.buildOperationsReadResult([existing]),
            JournalFixtures.buildOperationsReadResult([]),
          ],
        },
        deleteOperationResult: { kind: "deleted" },
        deletedOperationIds,
      }),
      getArchivedCount: () =>
        Promise.resolve({ kind: "read" as const, count: Journal.parseNonNegativeInt(1) }),
      getOperationDates: () =>
        Promise.resolve({
          kind: "read" as const,
          dates: { kind: "recorded" as const, first: existing.date, last: existing.date },
        }),
    };
    Testing.render(() => (
      <App
        plants={journal}
        operations={journal}
        attention={journal}
        substrates={journal}
        pesticideCatalog={journal}
        photos={JournalFixtures.noopPhotoClient}
      />
    ));
    await user.click(await Testing.screen.findByRole("button", { name: /Cemetery.*1 plant/ }));
    const card = await Testing.screen.findByRole("article", { name: "Fern" });

    await user.click(
      Testing.within(card).getByRole("button", { name: /Edit recent care operation/ }),
    );
    await user.click(Testing.screen.getByRole("button", { name: "Delete" }));
    const warning = Testing.screen.getByRole("alertdialog");
    await user.click(Testing.within(warning).getByRole("button", { name: "Delete permanently" }));

    await Testing.waitFor(() => {
      Vitest.expect(deletedOperationIds).toEqual([Journal.parseOperationId("o1")]);
    });
    await Testing.waitFor(() => {
      Vitest.expect(
        Testing.within(Testing.screen.getByRole("article", { name: "Fern" })).queryByText(
          "3rd of March",
        ),
      ).toBeNull();
    });
  });

  Vitest.it(
    "should ignore a stale post-delete refresh failure after leaving the garden",
    async () => {
      const user = userEvent.setup();
      let rejectGarden: (reason: Error) => void = () => undefined;
      const pendingGarden = new Promise<Journal.GetPlantsResult>((_resolve, reject) => {
        rejectGarden = reject;
      });
      const existing = JournalFixtures.buildCareOperation({
        id: "o1",
        date: "2026-03-03T00:00:00Z",
        moisture: "wet",
      });
      const base = JournalFixtures.buildJournal({
        getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
        attentionProjection: unavailableFicusAttention,
        getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult([existing])] },
        deleteOperationResult: { kind: "deleted" },
      });
      let gardenReads = 0;
      const journal = {
        ...base,
        getPlants: (status?: Journal.PlantStatus) =>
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
          photos={JournalFixtures.noopPhotoClient}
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

  Vitest.it("should keep another plant usable as archived attention catches up", async () => {
    const user = userEvent.setup();
    const ficusPlant = JournalFixtures.buildFicus();
    const monsteraPlant = JournalFixtures.buildMonstera();
    const bothPlantsAttention: Journal.AttentionProjection = {
      measuredAt: Journal.parseInstant("2026-01-01T00:00:00Z"),
      plants: [ficusPlant, monsteraPlant].map((plant) => ({
        plant: plant.id,
        watering: {
          kind: "unavailable" as const,
          sampleCount: Journal.parseNonNegativeInt(0),
          maybeElapsed: null,
        },
      })),
    };
    const base = JournalFixtures.buildJournal({
      attentionProjection: bothPlantsAttention,
      getPlantsResults: [
        { kind: "read", plants: [ficusPlant, monsteraPlant] },
        { kind: "read", plants: [monsteraPlant] },
      ],
      getOperationsByPlantId: {
        p1: [JournalFixtures.buildOperationsReadResult()],
        p2: [JournalFixtures.buildOperationsReadResult()],
      },
    });
    const journal = {
      ...base,
      getArchivedCount: () =>
        Promise.resolve({ kind: "read" as const, count: Journal.parseNonNegativeInt(1) }),
      archivePlant: () => Promise.resolve({ kind: "archived" as const }),
      logOperation: () =>
        Promise.resolve({ kind: "logged" as const, id: Journal.parseOperationId("recorded") }),
    };
    Testing.render(() => (
      <App
        plants={journal}
        operations={journal}
        attention={journal}
        substrates={journal}
        pesticideCatalog={journal}
        photos={JournalFixtures.noopPhotoClient}
      />
    ));
    await user.click(await Testing.screen.findByRole("button", { name: "Edit Fern" }));
    const archiveControl = Testing.screen.getByRole("button", { name: "Move to cemetery" });
    await user.click(archiveControl);
    await user.click(
      Testing.within(Testing.screen.getByRole("alertdialog")).getByRole("button", {
        name: "Move to cemetery",
      }),
    );
    const garden = await Testing.screen.findByRole("button", { name: /Garden.*1 plant/ });
    await Testing.waitFor(() => {
      Vitest.expect(garden).toHaveFocus();
    });
    const archiveRemaining = Testing.screen.getByRole("button", {
      name: "Edit Monstera deliciosa",
    });
    const gardenFocused = document.activeElement === garden;
    const remainingFocused = document.activeElement === archiveRemaining;
    await user.click(
      Testing.screen.getByRole("button", { name: "Log operation for Monstera deliciosa" }),
    );
    await user.click(Testing.screen.getByRole("button", { name: "Save operation" }));
    const remainingCard = await Testing.screen.findByRole("article", {
      name: "Monstera deliciosa",
    });

    Vitest.expect(gardenFocused).toBe(true);
    Vitest.expect(remainingFocused).toBe(false);
    Vitest.expect(remainingCard).toBeInTheDocument();
    Vitest.expect(Testing.screen.queryByRole("alert")).toBeNull();
  });

  Vitest.it(
    "should forget a recently archived plant once the feed stops including it",
    async () => {
      const user = userEvent.setup();
      const ficusPlant = JournalFixtures.buildFicus();
      const monsteraPlant = JournalFixtures.buildMonstera();
      const bothPlantsAttention: Journal.AttentionProjection = {
        measuredAt: Journal.parseInstant("2026-01-01T00:00:00Z"),
        plants: [ficusPlant, monsteraPlant].map((plant) => ({
          plant: plant.id,
          watering: {
            kind: "unavailable" as const,
            sampleCount: Journal.parseNonNegativeInt(0),
            maybeElapsed: null,
          },
        })),
      };
      const monsteraOnlyAttention: Journal.AttentionProjection = {
        measuredAt: Journal.parseInstant("2026-01-02T00:00:00Z"),
        plants: [
          {
            plant: monsteraPlant.id,
            watering: {
              kind: "unavailable",
              sampleCount: Journal.parseNonNegativeInt(0),
              maybeElapsed: null,
            },
          },
        ],
      };
      const base = JournalFixtures.buildJournal({
        attentionProjection: bothPlantsAttention,
        getPlantsResults: [
          { kind: "read", plants: [ficusPlant, monsteraPlant] },
          { kind: "read", plants: [monsteraPlant] },
        ],
        getOperationsByPlantId: {
          p1: [JournalFixtures.buildOperationsReadResult()],
          p2: [JournalFixtures.buildOperationsReadResult()],
        },
      });
      const journal = {
        ...base,
        archivePlant: () => Promise.resolve({ kind: "archived" as const }),
      };
      Testing.render(() => (
        <App
          plants={journal}
          operations={journal}
          attention={journal}
          substrates={journal}
          pesticideCatalog={journal}
          photos={JournalFixtures.noopPhotoClient}
        />
      ));
      await user.click(await Testing.screen.findByRole("button", { name: "Edit Fern" }));
      await user.click(Testing.screen.getByRole("button", { name: "Move to cemetery" }));
      await user.click(
        Testing.within(Testing.screen.getByRole("alertdialog")).getByRole("button", {
          name: "Move to cemetery",
        }),
      );
      await Testing.screen.findByRole("button", { name: /Garden.*1 plant/ });

      journal.pushAttention(bothPlantsAttention);
      await Testing.waitFor(() => {
        Vitest.expect(
          Testing.screen.getByRole("article", { name: "Monstera deliciosa" }),
        ).toBeInTheDocument();
      });
      Vitest.expect(Testing.screen.queryByRole("alert")).toBeNull();

      journal.pushAttention(monsteraOnlyAttention);

      await Testing.waitFor(() => {
        Vitest.expect(
          Testing.screen.getByRole("article", { name: "Monstera deliciosa" }),
        ).toBeInTheDocument();
      });
      Vitest.expect(Testing.screen.queryByRole("alert")).toBeNull();
    },
  );

  Vitest.it("should keep the archive warning open when the plant cannot be archived", async () => {
    const user = userEvent.setup();
    const cases = [
      { outcome: { kind: "plantMissing" as const }, message: "This plant no longer exists." },
      {
        outcome: { kind: "alreadyArchived" as const },
        message: "This plant was already archived.",
      },
      {
        outcome: { kind: "archiveFailed" as const, reason: new Error("private details") },
        message: "The plant could not be archived.",
      },
      { outcome: new Error("connection interrupted"), message: "The plant could not be archived." },
    ];
    for (const { outcome, message } of cases) {
      const base = JournalFixtures.buildJournal({
        getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
        attentionProjection: unavailableFicusAttention,
        getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
      });
      const journal = {
        ...base,
        archivePlant: () =>
          outcome instanceof Error ? Promise.reject(outcome) : Promise.resolve(outcome),
      };
      const view = Testing.render(() => (
        <App
          plants={journal}
          operations={journal}
          attention={journal}
          substrates={journal}
          pesticideCatalog={journal}
          photos={JournalFixtures.noopPhotoClient}
        />
      ));
      await user.click(await Testing.screen.findByRole("button", { name: "Edit Fern" }));
      await user.click(Testing.screen.getByRole("button", { name: "Move to cemetery" }));
      await user.click(
        Testing.within(Testing.screen.getByRole("alertdialog")).getByRole("button", {
          name: "Move to cemetery",
        }),
      );

      const alert = await Testing.screen.findByRole("alert");

      Vitest.expect(alert).toHaveTextContent(message);
      Vitest.expect(Testing.screen.getByRole("article", { name: "Fern" })).toBeInTheDocument();
      Vitest.expect(Testing.screen.getByRole("alertdialog")).toBeInTheDocument();
      Vitest.expect(Testing.screen.queryByText("private details")).toBeNull();
      view.unmount();
    }
  });

  Vitest.it(
    "should show a failed journal read after a successful archive cannot be refreshed",
    async () => {
      const user = userEvent.setup();
      const base = JournalFixtures.buildJournal({
        getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
        attentionProjection: unavailableFicusAttention,
        getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
      });
      let plantReads = 0;
      const journal = {
        ...base,
        getPlants: () =>
          plantReads++ === 0 ? base.getPlants() : Promise.reject(new Error("offline")),
        archivePlant: () => Promise.resolve({ kind: "archived" as const }),
      };
      Testing.render(() => (
        <App
          plants={journal}
          operations={journal}
          attention={journal}
          substrates={journal}
          pesticideCatalog={journal}
          photos={JournalFixtures.noopPhotoClient}
        />
      ));
      await Testing.screen.findByRole("article", { name: "Fern" });

      await user.click(Testing.screen.getByRole("button", { name: "Edit Fern" }));
      await user.click(Testing.screen.getByRole("button", { name: "Move to cemetery" }));
      await user.click(
        Testing.within(Testing.screen.getByRole("alertdialog")).getByRole("button", {
          name: "Move to cemetery",
        }),
      );

      const alert = await Testing.screen.findByRole("alert");

      Vitest.expect(alert).toHaveTextContent("The journal could not be loaded.");
      await Testing.waitFor(() => {
        Vitest.expect(Testing.screen.queryByRole("alertdialog")).toBeNull();
      });
    },
  );

  Vitest.it("should edit existing cemetery history without offering new operations", async () => {
    const user = userEvent.setup();
    const archivedPlant = {
      ...JournalFixtures.buildFicus(),
      details: { ...JournalFixtures.buildFicus().details, status: "archived" as const },
    };
    const recordedOperation = JournalFixtures.buildCareOperation({
      id: "recorded",
      date: "2026-03-03T08:00:00Z",
      moisture: "dry",
    });
    const editedOperation = {
      ...recordedOperation,
      details: { ...recordedOperation.details, maybeNote: Journal.parseNote("Recovered") },
    };
    const journal = {
      ...JournalFixtures.buildJournal({
        getPlantsResults: [
          { kind: "read", plants: [] },
          { kind: "read", plants: [archivedPlant] },
          { kind: "read", plants: [archivedPlant] },
        ],
        getOperationsByPlantId: {
          p1: [
            JournalFixtures.buildOperationsReadResult([recordedOperation]),
            JournalFixtures.buildOperationsReadResult([editedOperation]),
          ],
        },
        editOperationResult: { kind: "edited", operation: editedOperation },
      }),
      getArchivedCount: () =>
        Promise.resolve({ kind: "read" as const, count: Journal.parseNonNegativeInt(1) }),
      getOperationDates: () =>
        Promise.resolve({
          kind: "read" as const,
          dates: {
            kind: "recorded" as const,
            first: recordedOperation.date,
            last: recordedOperation.date,
          },
        }),
    };
    Testing.render(() => (
      <App
        plants={journal}
        operations={journal}
        attention={journal}
        substrates={journal}
        pesticideCatalog={journal}
        photos={JournalFixtures.noopPhotoClient}
      />
    ));
    await user.click(await Testing.screen.findByRole("button", { name: /Cemetery.*1 plant/ }));
    const card = await Testing.screen.findByRole("article", { name: "Fern" });

    await user.click(
      Testing.within(card).getByRole("button", { name: /Edit recent care operation/ }),
    );
    await user.type(Testing.screen.getByRole("textbox", { name: "Notes" }), "Recovered");
    await user.click(Testing.screen.getByRole("button", { name: "Save operation" }));

    Vitest.expect(await Testing.within(card).findByText("Recovered")).toBeInTheDocument();
    Vitest.expect(Testing.within(card).queryByRole("button", { name: /Log operation/ })).toBeNull();
  });

  Vitest.it("should log care and refresh the plant's operation history", async () => {
    const user = userEvent.setup();
    const startViewTransition = Vitest.vi.fn((update: () => void) => {
      update();
      return { updateCallbackDone: Promise.resolve() } as ViewTransition;
    });
    Object.defineProperty(document, "startViewTransition", {
      configurable: true,
      value: startViewTransition,
    });
    const loggedOperations: {
      plantId: string;
      date: Journal.Instant;
      details: Journal.OperationDetails;
    }[] = [];
    const journal = JournalFixtures.buildJournal({
      getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
      attentionProjection: unavailableFicusAttention,
      getOperationsByPlantId: {
        p1: [
          JournalFixtures.buildOperationsReadResult(),
          JournalFixtures.buildOperationsReadResult([
            JournalFixtures.buildCareOperation({
              id: "new",
              date: "2026-05-05T00:00:00Z",
              moisture: "wet",
              maybeNote: "Recovered",
            }),
          ]),
        ],
      },
      logOperationResult: { kind: "logged", id: Journal.parseOperationId("new") },
      loggedOperations,
    });
    Testing.render(() => (
      <App
        plants={journal}
        operations={journal}
        attention={journal}
        substrates={journal}
        pesticideCatalog={journal}
        photos={JournalFixtures.noopPhotoClient}
      />
    ));
    await Testing.screen.findByRole("article", { name: "Fern" });

    const trigger = Testing.screen.getByRole("button", { name: "Log operation for Fern" });
    await user.click(trigger);
    await user.click(Testing.screen.getByRole("checkbox", { name: "Watered" }));
    await user.selectOptions(Testing.screen.getByRole("combobox", { name: "Moisture" }), "wet");
    await user.type(Testing.screen.getByRole("textbox", { name: "Notes" }), "Recovered");
    const selectedDate = Testing.screen.getByLabelText<HTMLInputElement>("Date and time").value;
    await user.click(Testing.screen.getByRole("button", { name: "Save operation" }));

    await Testing.screen.findByText("5th of May");
    const logControl = Testing.screen.getByRole("button", { name: "Log operation for Fern" });
    await Testing.waitFor(() => {
      Vitest.expect(logControl).toHaveFocus();
    });
    const expectedOperation: Journal.OperationDetails = {
      kind: "care",
      actions: new Set(["watered"]),
      pesticides: new Set(),
      moisture: "wet",
      maybeNote: Journal.parseNote("Recovered"),
    };
    const expectedLoggedOperations = [
      {
        plantId: "p1",
        date: Journal.parseInstant(new Date(selectedDate).toISOString()),
        details: expectedOperation,
      },
    ];
    Vitest.expect(startViewTransition).toHaveBeenCalledOnce();
    Vitest.expect(loggedOperations).toEqual(expectedLoggedOperations);
  });

  Vitest.it("should edit repot details without allowing its operation type to change", async () => {
    const user = userEvent.setup();
    const editedOperations: { operationId: string; details: Journal.OperationDetails }[] = [];
    const existing = JournalFixtures.buildRepotOperation("o1", "2026-03-03T00:00:00Z");
    const updated = {
      ...existing,
      details: {
        kind: "repot" as const,
        substrate: Journal.makeSubstrate([
          { component: perliteId, share: Journal.parsePercentage(80) },
        ]),
        maybeNote: Journal.parseNote("Less perlite"),
      },
    };
    const currentPlant = JournalFixtures.buildFicus();
    const freshPlant = {
      ...currentPlant,
      details: { ...currentPlant.details, substrate: updated.details.substrate },
    };
    const journal = JournalFixtures.buildJournal({
      attentionProjection: unavailableFicusAttention,
      getPlantsResults: [
        { kind: "read", plants: [currentPlant] },
        { kind: "read", plants: [freshPlant] },
      ],
      getOperationsByPlantId: {
        p1: [
          JournalFixtures.buildOperationsReadResult([existing]),
          JournalFixtures.buildOperationsReadResult([updated]),
        ],
      },
      editOperationResult: { kind: "edited", operation: updated },
      editedOperations,
    });

    Testing.render(() => (
      <App
        plants={journal}
        operations={journal}
        attention={journal}
        substrates={journal}
        pesticideCatalog={journal}
        photos={JournalFixtures.noopPhotoClient}
      />
    ));
    await Testing.screen.findByText("3rd of March");

    const trigger = Testing.screen.getByRole("button", {
      name: "Edit recent repot operation 1 from 3rd of March",
    });
    await user.click(trigger);
    Vitest.expect(Testing.screen.getByRole("combobox", { name: "Operation type" })).toBeDisabled();
    const share = Testing.screen.getByRole("spinbutton", { name: "Component 1 share" });
    await user.clear(share);
    await user.type(share, "80");
    await user.type(Testing.screen.getByRole("textbox", { name: "Notes" }), "Less perlite");
    await user.click(Testing.screen.getByRole("button", { name: "Save operation" }));

    const expectedOperation: Journal.OperationDetails = {
      kind: "repot",
      substrate: Journal.makeSubstrate([
        { component: perliteId, share: Journal.parsePercentage(80) },
      ]),
      maybeNote: Journal.parseNote("Less perlite"),
    };
    await Testing.waitFor(() => {
      Vitest.expect(editedOperations).toEqual([{ operationId: "o1", details: expectedOperation }]);
    });
    Vitest.expect(await Testing.screen.findByText("Less perlite")).toBeInTheDocument();
    const card = Testing.screen.getByRole("article", { name: "Fern" });
    Vitest.expect(card).toHaveTextContent("Perlite 80%");
    await Testing.waitFor(() => {
      const editControl = Testing.screen.getByRole("button", {
        name: "Edit recent repot operation 1 from 3rd of March",
      });
      Vitest.expect(editControl).toHaveFocus();
    });
  });

  Vitest.it("should show fresh substrate after a repot despite stale attention", async () => {
    const user = userEvent.setup();
    const currentPlant = JournalFixtures.buildFicus();
    const freshPlant = {
      ...currentPlant,
      details: {
        ...currentPlant.details,
        substrate: Journal.makeSubstrate([
          { component: perliteId, share: Journal.parsePercentage(80) },
        ]),
      },
    };
    const journal = JournalFixtures.buildJournal({
      getPlantsResults: [
        { kind: "read", plants: [currentPlant] },
        { kind: "read", plants: [freshPlant] },
      ],
      attentionProjection: unavailableFicusAttention,
      getOperationsByPlantId: {
        p1: [
          JournalFixtures.buildOperationsReadResult(),
          JournalFixtures.buildOperationsReadResult([
            JournalFixtures.buildRepotOperation("new", "2026-09-23T09:00:00Z"),
          ]),
        ],
      },
      logOperationResult: { kind: "logged", id: Journal.parseOperationId("new") },
    });

    Testing.render(() => (
      <App
        plants={journal}
        operations={journal}
        attention={journal}
        substrates={journal}
        pesticideCatalog={journal}
        photos={JournalFixtures.noopPhotoClient}
      />
    ));
    const card = await Testing.screen.findByRole("article", { name: "Fern" });
    Vitest.expect(Testing.within(card).getByText("Perlite 100%")).toBeInTheDocument();

    await user.click(Testing.screen.getByRole("button", { name: "Log operation for Fern" }));
    await user.selectOptions(
      Testing.screen.getByRole("combobox", { name: "Operation type" }),
      "repot",
    );
    await user.click(Testing.screen.getByRole("button", { name: "Save operation" }));

    await Testing.waitFor(() => {
      Vitest.expect(Testing.within(card).getByText("Perlite 80%")).toBeInTheDocument();
    });
  });

  Vitest.it("should preserve the current substrate after logging an older repot", async () => {
    const user = userEvent.setup();
    const currentPlant = JournalFixtures.buildFicus();
    const journal = JournalFixtures.buildJournal({
      getPlantsResults: [
        { kind: "read", plants: [currentPlant] },
        { kind: "read", plants: [currentPlant] },
      ],
      attentionProjection: unavailableFicusAttention,
      getOperationsByPlantId: {
        p1: [
          JournalFixtures.buildOperationsReadResult(),
          JournalFixtures.buildOperationsReadResult([
            JournalFixtures.buildRepotOperation("old", "2026-01-01T09:00:00Z"),
          ]),
        ],
      },
      logOperationResult: { kind: "logged", id: Journal.parseOperationId("old") },
    });
    Testing.render(() => (
      <App
        plants={journal}
        operations={journal}
        attention={journal}
        substrates={journal}
        pesticideCatalog={journal}
        photos={JournalFixtures.noopPhotoClient}
      />
    ));
    await Testing.screen.findByRole("article", { name: "Fern" });

    await user.click(Testing.screen.getByRole("button", { name: "Log operation for Fern" }));
    await user.selectOptions(
      Testing.screen.getByRole("combobox", { name: "Operation type" }),
      "repot",
    );
    const date = Testing.screen.getByLabelText("Date and time");
    await user.clear(date);
    await user.type(date, "2026-01-01T09:00");
    await user.click(Testing.screen.getByRole("button", { name: "Save operation" }));

    const card = await Testing.screen.findByRole("article", { name: "Fern" });
    await Testing.screen.findByText("1st of January");
    Vitest.expect(Testing.within(card).getAllByText("Perlite 100%")).toHaveLength(2);
  });

  Vitest.it("should trap Tab and close the operation editor with Escape", async () => {
    const user = userEvent.setup();
    const journal = JournalFixtures.buildJournal({
      getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
      attentionProjection: unavailableFicusAttention,
      getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
    });
    const { container } = Testing.render(() => (
      <App
        plants={journal}
        operations={journal}
        attention={journal}
        substrates={journal}
        pesticideCatalog={journal}
        photos={JournalFixtures.noopPhotoClient}
      />
    ));
    const current = Testing.within(container);
    await current.findByRole("article", { name: "Fern" });
    const header = current.getByRole("heading", { name: "Plant Journal" }).closest("header");
    const journalRows = current.getByRole("region", { name: "Garden" });

    const trigger = current.getByRole("button", { name: "Log operation for Fern" });
    await user.click(trigger);
    const dialog = current.getByRole("dialog", { name: "Operation editor" });
    Vitest.expect(document.activeElement).toBe(dialog);
    Vitest.expect(header).toHaveProperty("inert", true);
    Vitest.expect(journalRows).toHaveProperty("inert", true);
    await user.keyboard("{Enter}");
    Vitest.expect(current.getByRole("dialog", { name: "Operation editor" })).toBeInTheDocument();

    const fields = Testing.within(dialog);
    const collapse = fields.getByRole("button", { name: "Collapse operation editor" });
    const save = fields.getByRole("button", { name: "Save operation" });
    await user.tab({ shift: true });
    Vitest.expect(save).toHaveFocus();
    await user.tab();
    Vitest.expect(collapse).toHaveFocus();
    await user.tab();
    Vitest.expect(fields.getByLabelText("Date and time")).toHaveFocus();
    await user.keyboard("{Escape}");

    await Testing.waitFor(() => {
      Vitest.expect(current.queryByRole("dialog")).not.toBeInTheDocument();
      Vitest.expect(header).toHaveProperty("inert", false);
      Vitest.expect(journalRows).toHaveProperty("inert", false);
      Vitest.expect(trigger).toHaveFocus();
    });
  });

  Vitest.it("should add and edit substrate components from the repot form", async () => {
    const user = userEvent.setup();
    const pumiceId = Journal.parseSubstrateComponentId("00000000-0000-4000-8000-000000000005");
    const addedComponents: Journal.SubstrateComponentData[] = [];
    const editedComponents: {
      id: ReturnType<typeof Journal.parseSubstrateComponentId>;
      data: Journal.SubstrateComponentData;
    }[] = [];
    const addedComponent = { name: Journal.parseSubstrateComponentName("Pumice"), maybeInfo: null };
    const editedComponent = {
      name: Journal.parseSubstrateComponentName("Fine perlite"),
      maybeInfo: null,
    };
    const journal = JournalFixtures.buildJournal({
      getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
      attentionProjection: unavailableFicusAttention,
      getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
      componentAddResult: {
        kind: "added",
        entry: { id: pumiceId, data: addedComponent, status: "active" },
      },
      componentEditResult: {
        kind: "edited",
        entry: { id: perliteId, data: editedComponent, status: "active" },
      },
      addedComponents,
      editedComponents,
    });
    Testing.render(() => (
      <App
        plants={journal}
        operations={journal}
        attention={journal}
        substrates={journal}
        pesticideCatalog={journal}
        photos={JournalFixtures.noopPhotoClient}
      />
    ));
    await Testing.screen.findByRole("article", { name: "Fern" });

    await user.click(Testing.screen.getByRole("button", { name: "Log operation for Fern" }));
    await user.selectOptions(
      Testing.screen.getByRole("combobox", { name: "Operation type" }),
      "repot",
    );
    await user.click(Testing.screen.getByRole("button", { name: "Edit Perlite" }));
    const componentEditor = Testing.screen.getByRole("dialog", {
      name: "Substrate component editor",
    });
    Vitest.expect(componentEditor).toBeInTheDocument();
    const name = Testing.screen.getByRole("textbox", { name: "Name" });
    await user.clear(name);
    await user.type(name, "Fine perlite");
    await user.click(Testing.screen.getByRole("button", { name: "Save" }));
    await Testing.waitForElementToBeRemoved(() =>
      Testing.screen.queryByRole("dialog", { name: "Substrate component editor" }),
    );
    Vitest.expect(Testing.screen.getByText("Fine perlite 100%")).toBeInTheDocument();

    await user.click(Testing.screen.getByRole("button", { name: "Define new component" }));
    await user.type(Testing.screen.getByRole("textbox", { name: "Name" }), "Pumice");
    await user.click(Testing.screen.getByRole("button", { name: "Save" }));
    const componentSelect = Testing.screen.getByRole("combobox", { name: "Component 1" });
    await Testing.waitFor(() => {
      Vitest.expect(componentSelect).toHaveTextContent("Pumice");
    });
    await Testing.waitFor(() => {
      const editor = Testing.screen.queryByRole("dialog", { name: "Substrate component editor" });
      Vitest.expect(editor).toBeNull();
    });
    Vitest.expect(addedComponents).toEqual([addedComponent]);
    Vitest.expect(editedComponents).toEqual([{ id: perliteId, data: editedComponent }]);
  });

  Vitest.it("should save, load, and delete a substrate mix from the repot form", async () => {
    const user = userEvent.setup();
    const pineBarkId = Journal.parseSubstrateComponentId("00000000-0000-4000-8000-000000000004");
    const existingMixId = Journal.parseSubstrateMixId("00000000-0000-4000-8000-000000000011");
    const existingMix: Journal.SubstrateMix = {
      id: existingMixId,
      name: Journal.parseSubstrateMixName("Bark mix"),
      maybeNotes: null,
      substrate: Journal.makeSubstrate([
        { component: pineBarkId, share: Journal.parsePercentage(100) },
      ]),
    };
    const savedMixId = Journal.parseSubstrateMixId("00000000-0000-4000-8000-000000000012");
    const savedMix: Journal.SubstrateMix = {
      id: savedMixId,
      name: Journal.parseSubstrateMixName("Perlite mix"),
      maybeNotes: null,
      substrate: Journal.makeSubstrate([
        { component: perliteId, share: Journal.parsePercentage(100) },
      ]),
    };
    const addedMixes: {
      name: Journal.SubstrateMixName;
      maybeNotes: Journal.SubstrateMixNotes | null;
      substrate: Journal.Substrate;
    }[] = [];
    const deletedMixes: Journal.SubstrateMixId[] = [];
    const journal = JournalFixtures.buildJournal({
      getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
      attentionProjection: unavailableFicusAttention,
      getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
      getSubstrateMixesResult: { kind: "read", entries: [existingMix] },
      mixAddResult: { kind: "added", entry: savedMix },
      mixDeleteResult: { kind: "deleted" },
      addedMixes,
      deletedMixes,
    });
    Testing.render(() => (
      <App
        plants={journal}
        operations={journal}
        attention={journal}
        substrates={journal}
        pesticideCatalog={journal}
        photos={JournalFixtures.noopPhotoClient}
      />
    ));
    await Testing.screen.findByRole("article", { name: "Fern" });

    await user.click(Testing.screen.getByRole("button", { name: "Log operation for Fern" }));
    await user.selectOptions(
      Testing.screen.getByRole("combobox", { name: "Operation type" }),
      "repot",
    );

    await user.click(Testing.screen.getByRole("button", { name: "Save mix" }));
    const saveSheet = Testing.screen.getByRole("dialog", { name: "Save substrate mix" });
    await user.type(
      Testing.within(saveSheet).getByRole("textbox", { name: "Name" }),
      "Perlite mix",
    );
    await user.click(Testing.within(saveSheet).getByRole("button", { name: "Save" }));
    await Testing.waitFor(() => {
      Vitest.expect(
        Testing.screen.queryByRole("dialog", { name: "Save substrate mix" }),
      ).toBeNull();
    });
    Vitest.expect(addedMixes).toEqual([
      {
        name: Journal.parseSubstrateMixName("Perlite mix"),
        maybeNotes: null,
        substrate: Journal.makeSubstrate([
          { component: perliteId, share: Journal.parsePercentage(100) },
        ]),
      },
    ]);

    await user.click(Testing.screen.getByRole("button", { name: "Load saved mix" }));
    const loadSheet = Testing.screen.getByRole("dialog", { name: "Load substrate mix" });
    Vitest.expect(Testing.within(loadSheet).getByText("Bark mix")).toBeInTheDocument();
    Vitest.expect(Testing.within(loadSheet).getByText("Perlite mix")).toBeInTheDocument();
    const [barkMixLoad] = Testing.within(loadSheet).getAllByRole("button", { name: "Load" });
    if (barkMixLoad === undefined) throw new Error("expected a Load button for Bark mix");
    await user.click(barkMixLoad);
    await Testing.waitFor(() => {
      Vitest.expect(
        Testing.screen.queryByRole("dialog", { name: "Load substrate mix" }),
      ).toBeNull();
    });
    Vitest.expect(Testing.screen.getByRole("combobox", { name: "Component 1" })).toHaveValue(
      pineBarkId,
    );

    await user.click(Testing.screen.getByRole("button", { name: "Load saved mix" }));
    await user.click(Testing.screen.getByRole("button", { name: "Delete Perlite mix" }));
    const cancelWarning = Testing.screen.getByRole("alertdialog", { name: "Delete Perlite mix" });
    await user.click(Testing.within(cancelWarning).getByRole("button", { name: "Cancel" }));
    await Testing.waitFor(() => {
      Vitest.expect(Testing.screen.queryByRole("alertdialog")).toBeNull();
    });
    Vitest.expect(deletedMixes).toEqual([]);

    await user.click(Testing.screen.getByRole("button", { name: "Delete Perlite mix" }));
    const confirmWarning = Testing.screen.getByRole("alertdialog", { name: "Delete Perlite mix" });
    await user.click(
      Testing.within(confirmWarning).getByRole("button", { name: "Delete permanently" }),
    );
    await Testing.waitFor(() => {
      Vitest.expect(Testing.screen.queryByRole("alertdialog")).toBeNull();
    });
    Vitest.expect(deletedMixes).toEqual([savedMixId]);
    Vitest.expect(Testing.screen.queryByText("Perlite mix")).not.toBeInTheDocument();
    Vitest.expect(Testing.screen.getByText("Bark mix")).toBeInTheDocument();

    await user.click(Testing.screen.getByRole("button", { name: "Collapse load mix editor" }));
    await Testing.waitFor(() => {
      Vitest.expect(
        Testing.screen.queryByRole("dialog", { name: "Load substrate mix" }),
      ).toBeNull();
    });
  });

  Vitest.it(
    "should keep a duplicate substrate mix out of the catalog and surface delete failures",
    async () => {
      const user = userEvent.setup();
      const existingMixId = Journal.parseSubstrateMixId("00000000-0000-4000-8000-000000000013");
      const existingMix: Journal.SubstrateMix = {
        id: existingMixId,
        name: Journal.parseSubstrateMixName("Existing mix"),
        maybeNotes: null,
        substrate: Journal.makeSubstrate([
          { component: perliteId, share: Journal.parsePercentage(100) },
        ]),
      };
      const journal = {
        ...JournalFixtures.buildJournal({
          getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
          attentionProjection: unavailableFicusAttention,
          getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
          getSubstrateMixesResult: { kind: "read", entries: [existingMix] },
          mixAddResult: { kind: "duplicateSubstrate" },
        }),
      };
      Testing.render(() => (
        <App
          plants={journal}
          operations={journal}
          attention={journal}
          substrates={journal}
          pesticideCatalog={journal}
          photos={JournalFixtures.noopPhotoClient}
        />
      ));
      await Testing.screen.findByRole("article", { name: "Fern" });

      await user.click(Testing.screen.getByRole("button", { name: "Log operation for Fern" }));
      await user.selectOptions(
        Testing.screen.getByRole("combobox", { name: "Operation type" }),
        "repot",
      );
      await user.click(Testing.screen.getByRole("button", { name: "Save mix" }));
      const saveSheet = Testing.screen.getByRole("dialog", { name: "Save substrate mix" });
      await user.type(
        Testing.within(saveSheet).getByRole("textbox", { name: "Name" }),
        "Existing mix",
      );
      await user.click(Testing.within(saveSheet).getByRole("button", { name: "Save" }));
      Vitest.expect(await Testing.within(saveSheet).findByRole("alert")).toHaveTextContent(
        "A mix with these exact components and shares is already saved.",
      );

      await user.click(
        Testing.within(saveSheet).getByRole("button", { name: "Collapse save mix editor" }),
      );
      await Testing.waitFor(() => {
        Vitest.expect(
          Testing.screen.queryByRole("dialog", { name: "Save substrate mix" }),
        ).toBeNull();
      });

      await user.click(Testing.screen.getByRole("button", { name: "Load saved mix" }));
      await user.click(Testing.screen.getByRole("button", { name: "Delete Existing mix" }));
      const failedWarning = Testing.screen.getByRole("alertdialog", {
        name: "Delete Existing mix",
      });
      await user.click(
        Testing.within(failedWarning).getByRole("button", { name: "Delete permanently" }),
      );
      Vitest.expect(await Testing.within(failedWarning).findByRole("alert")).toHaveTextContent(
        "The mix could not be deleted.",
      );

      journal.deleteSubstrateMix = () => Promise.reject(new Error("offline"));
      await user.click(
        Testing.within(failedWarning).getByRole("button", { name: "Delete permanently" }),
      );
      Vitest.expect(await Testing.within(failedWarning).findByRole("alert")).toHaveTextContent(
        "The mix could not be deleted.",
      );
    },
  );

  Vitest.it("should keep the operation open after a collapsed pesticide editor saves", async () => {
    const user = userEvent.setup();
    const journal = JournalFixtures.buildJournal({
      getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
      attentionProjection: unavailableFicusAttention,
      getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
    });
    let finishSave!: (result: Journal.CatalogAddResult<Journal.Pesticide>) => void;
    const save = new Promise<Journal.CatalogAddResult<Journal.Pesticide>>((resolve) => {
      finishSave = resolve;
    });
    const addPesticide = Vitest.vi.fn(() => save);
    Testing.render(() => (
      <App
        plants={journal}
        operations={journal}
        attention={journal}
        substrates={journal}
        pesticideCatalog={{ ...journal, addPesticide }}
        photos={JournalFixtures.noopPhotoClient}
      />
    ));
    await Testing.screen.findByRole("article", { name: "Fern" });

    await user.click(Testing.screen.getByRole("button", { name: "Log operation for Fern" }));
    await user.click(Testing.screen.getByRole("checkbox", { name: "Pesticide" }));
    await user.click(Testing.screen.getByRole("button", { name: "Define new pesticide" }));
    const editor = Testing.screen.getByRole("dialog", { name: "Pesticide editor" });
    await user.type(Testing.within(editor).getByRole("textbox", { name: "Name" }), "Neem oil");
    await user.click(Testing.within(editor).getByRole("button", { name: "Save" }));
    Vitest.expect(addPesticide).toHaveBeenCalledOnce();
    Vitest.vi.useFakeTimers();
    try {
      const timedUser = user.setup({ advanceTimers: Vitest.vi.advanceTimersByTime });
      await timedUser.click(
        Testing.within(editor).getByRole("button", { name: "Collapse pesticide editor" }),
      );
      await Vitest.vi.runAllTimersAsync();
      Vitest.expect(editor).not.toBeInTheDocument();

      finishSave({
        kind: "added",
        entry: {
          id: Journal.parsePesticideId("00000000-0000-4000-8001-000000000003"),
          data: {
            name: Journal.parsePesticideName("Neem oil"),
            type: "fungicide",
            maybeInfo: null,
          },
          status: "active",
        },
      });
      await Vitest.vi.runAllTimersAsync();
    } finally {
      Vitest.vi.useRealTimers();
    }

    const operation = Testing.screen.getByRole("dialog", { name: "Operation editor" });
    Vitest.expect(
      Testing.within(operation).getByRole("checkbox", { name: "Neem oil" }),
    ).toBeInTheDocument();
  });

  Vitest.it("should add and edit pesticides from the care form", async () => {
    const user = userEvent.setup();
    const neemId = Journal.parsePesticideId("00000000-0000-4000-8001-000000000003");
    const soapId = Journal.parsePesticideId("00000000-0000-4000-8001-000000000004");
    const addedPesticides: Journal.PesticideData[] = [];
    const editedPesticides: {
      id: ReturnType<typeof Journal.parsePesticideId>;
      data: Journal.PesticideData;
    }[] = [];
    const pesticides = [
      {
        id: neemId,
        data: {
          name: Journal.parsePesticideName("Neem oil"),
          type: "insecticide" as const,
          maybeInfo: null,
        },
        status: "active" as const,
      },
      {
        id: Journal.parsePesticideId("00000000-0000-4000-8001-000000000006"),
        data: {
          name: Journal.parsePesticideName("Spinosad"),
          type: "insecticide" as const,
          maybeInfo: null,
        },
        status: "active" as const,
      },
    ];
    const addedPesticide: Journal.PesticideData = {
      name: Journal.parsePesticideName("Insecticidal soap"),
      type: "insecticide",
      maybeInfo: null,
    };
    const editedPesticide: Journal.PesticideData = {
      name: Journal.parsePesticideName("Neem concentrate"),
      type: "treatment",
      maybeInfo: Journal.parsePesticideInfo("Dilute first"),
    };
    const existingOperation = JournalFixtures.buildCareOperation({
      id: "o1",
      date: "2026-03-03T00:00:00Z",
      moisture: "wet",
      actions: new Set(["pesticide"]),
      pesticides: new Set([neemId]),
    });
    const journal = JournalFixtures.buildJournal({
      getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
      attentionProjection: unavailableFicusAttention,
      getOperationsByPlantId: {
        p1: [JournalFixtures.buildOperationsReadResult([existingOperation])],
      },
      getPesticidesResult: { kind: "read", entries: pesticides },
      pesticideAddResult: {
        kind: "added",
        entry: { id: soapId, data: addedPesticide, status: "active" },
      },
      pesticideEditResult: {
        kind: "edited",
        entry: { id: neemId, data: editedPesticide, status: "active" },
      },
      addedPesticides,
      editedPesticides,
    });
    Testing.render(() => (
      <App
        plants={journal}
        operations={journal}
        attention={journal}
        substrates={journal}
        pesticideCatalog={journal}
        photos={JournalFixtures.noopPhotoClient}
      />
    ));
    await Testing.screen.findByRole("article", { name: "Fern" });

    await user.click(Testing.screen.getByRole("button", { name: "Log operation for Fern" }));
    const operation = Testing.screen.getByRole("dialog", { name: "Operation editor" });
    await user.type(
      Testing.within(operation).getByRole("textbox", { name: "Notes" }),
      "Draft treatment notes",
    );
    await user.click(Testing.screen.getByRole("checkbox", { name: "Pesticide" }));
    Vitest.expect(Testing.screen.getAllByLabelText("Insecticide")).toHaveLength(2);
    await user.click(Testing.screen.getByRole("button", { name: "Edit Neem oil" }));
    Vitest.expect(
      Testing.screen.queryByRole("dialog", { name: "Pesticide editor" }),
    ).toBeInTheDocument();
    const name = Testing.screen.getByRole("textbox", { name: "Name" });
    await user.clear(name);
    await user.type(name, "Neem concentrate");
    await user.selectOptions(Testing.screen.getByRole("combobox", { name: "Type" }), "treatment");
    const info = Testing.screen.getByRole("textbox", { name: "Info" });
    await user.clear(info);
    await user.type(info, "Dilute first");
    await user.click(Testing.screen.getByRole("button", { name: "Save" }));
    await Testing.waitFor(() => {
      const editor = Testing.screen.queryByRole("dialog", { name: "Pesticide editor" });
      Vitest.expect(editor).toBeNull();
    });
    const editNeem = Testing.screen.getByRole("button", { name: "Edit Neem concentrate" });
    const pesticidesTerm = Testing.screen.getByText("Pesticides", { selector: "dt" });
    Vitest.expect(editNeem).toBeInTheDocument();
    Vitest.expect(pesticidesTerm.nextElementSibling).toHaveTextContent("Neem concentrate");

    await user.click(Testing.screen.getByRole("button", { name: "Define new pesticide" }));
    await user.type(Testing.screen.getByRole("textbox", { name: "Name" }), "Insecticidal soap");
    await user.selectOptions(Testing.screen.getByRole("combobox", { name: "Type" }), "insecticide");
    await user.click(Testing.screen.getByRole("button", { name: "Save" }));
    const addedSoap = await Testing.screen.findByRole("checkbox", { name: "Insecticidal soap" });
    Vitest.expect(addedSoap).toBeInTheDocument();
    await Testing.waitFor(() => {
      const editor = Testing.screen.queryByRole("dialog", { name: "Pesticide editor" });
      Vitest.expect(editor).toBeNull();
    });
    Vitest.expect(addedPesticides).toEqual([addedPesticide]);
    Vitest.expect(editedPesticides).toEqual([{ id: neemId, data: editedPesticide }]);
    await user.click(Testing.screen.getByRole("button", { name: "Edit Neem concentrate" }));
    await user.keyboard("{Escape}");
    Vitest.expect(
      Testing.screen.queryByRole("dialog", { name: "Pesticide editor" }),
    ).toBeInTheDocument();
    await user.keyboard("{Escape}");
    await Testing.waitFor(() => {
      const editor = Testing.screen.queryByRole("dialog", { name: "Pesticide editor" });
      const editControl = Testing.screen.getByRole("button", { name: "Edit Neem concentrate" });
      Vitest.expect(editor).toBeNull();
      Vitest.expect(editControl).toHaveFocus();
    });
    Vitest.expect(operation).toBeInTheDocument();
    Vitest.expect(Testing.within(operation).getByRole("textbox", { name: "Notes" })).toHaveValue(
      "Draft treatment notes",
    );
    await user.click(Testing.screen.getByRole("button", { name: "Edit Neem concentrate" }));
    const editor = Testing.screen.getByRole("dialog", { name: "Pesticide editor" });
    const collapseOperation = Testing.within(operation).getByRole("button", {
      name: "Collapse operation editor",
    });
    Vitest.expect(operation).toHaveProperty("inert", true);
    await user.click(
      Testing.within(editor).getByRole("button", { name: "Collapse pesticide editor" }),
    );
    Vitest.expect(editor).toBeInTheDocument();
    Vitest.expect(operation).toBeInTheDocument();
    await Testing.waitFor(() => {
      Vitest.expect(editor).not.toBeInTheDocument();
    });
    Vitest.expect(operation).toHaveProperty("inert", false);
    await user.click(collapseOperation);
    await Testing.waitFor(() => {
      Vitest.expect(Testing.screen.queryByRole("dialog")).not.toBeInTheDocument();
    });
  });

  Vitest.it(
    "should archive an active pesticide, close its editor, and stop listing it for new selection",
    async () => {
      const user = userEvent.setup();
      const neemId = Journal.parsePesticideId("00000000-0000-4000-8001-000000000003");
      const soapId = Journal.parsePesticideId("00000000-0000-4000-8001-000000000004");
      const soap = {
        id: soapId,
        data: {
          name: Journal.parsePesticideName("Insecticidal soap"),
          type: "insecticide" as const,
          maybeInfo: null,
        },
        status: "active" as const,
      };
      const archivedPesticides: Journal.PesticideId[] = [];
      const journal = JournalFixtures.buildJournal({
        getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
        attentionProjection: unavailableFicusAttention,
        getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
        getPesticidesResult: {
          kind: "read",
          entries: [
            {
              id: neemId,
              data: {
                name: Journal.parsePesticideName("Neem oil"),
                type: "insecticide",
                maybeInfo: null,
              },
              status: "active",
            },
            soap,
          ],
        },
        pesticideArchiveResult: {
          kind: "archived",
          entry: {
            id: neemId,
            data: {
              name: Journal.parsePesticideName("Neem oil"),
              type: "insecticide",
              maybeInfo: null,
            },
            status: "archived",
          },
        },
        archivedPesticides,
      });
      Testing.render(() => (
        <App
          plants={journal}
          operations={journal}
          attention={journal}
          substrates={journal}
          pesticideCatalog={journal}
          photos={JournalFixtures.noopPhotoClient}
        />
      ));
      await Testing.screen.findByRole("article", { name: "Fern" });

      await user.click(Testing.screen.getByRole("button", { name: "Log operation for Fern" }));
      const operation = Testing.screen.getByRole("dialog", { name: "Operation editor" });
      await user.click(Testing.screen.getByRole("checkbox", { name: "Pesticide" }));
      await user.click(Testing.screen.getByRole("button", { name: "Edit Neem oil" }));
      await user.click(Testing.screen.getByRole("button", { name: "Archive" }));
      const warning = Testing.screen.getByRole("alertdialog");
      await user.click(
        Testing.within(warning).getByRole("button", { name: "Archive permanently" }),
      );

      await Testing.waitFor(() => {
        Vitest.expect(
          Testing.screen.queryByRole("dialog", { name: "Pesticide editor" }),
        ).toBeNull();
      });
      Vitest.expect(Testing.screen.queryByRole("alertdialog")).toBeNull();
      Vitest.expect(
        Testing.screen.queryByRole("checkbox", { name: "Neem oil" }),
      ).not.toBeInTheDocument();
      Vitest.expect(
        Testing.screen.getByRole("checkbox", { name: "Insecticidal soap" }),
      ).toBeInTheDocument();
      Vitest.expect(Testing.screen.getByRole("dialog", { name: "Operation editor" })).toBe(
        operation,
      );
      Vitest.expect(archivedPesticides).toEqual([neemId]);
    },
  );

  Vitest.it(
    "should archive a substrate component and close its editor while the operation sheet stays open",
    async () => {
      const user = userEvent.setup();
      const journal = JournalFixtures.buildJournal({
        getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
        attentionProjection: unavailableFicusAttention,
        getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
        componentArchiveResult: {
          kind: "archived",
          entry: {
            id: perliteId,
            data: { name: Journal.parseSubstrateComponentName("Perlite"), maybeInfo: null },
            status: "archived",
          },
        },
      });
      Testing.render(() => (
        <App
          plants={journal}
          operations={journal}
          attention={journal}
          substrates={journal}
          pesticideCatalog={journal}
          photos={JournalFixtures.noopPhotoClient}
        />
      ));
      await Testing.screen.findByRole("article", { name: "Fern" });

      await user.click(Testing.screen.getByRole("button", { name: "Log operation for Fern" }));
      const operation = Testing.screen.getByRole("dialog", { name: "Operation editor" });
      await user.selectOptions(
        Testing.screen.getByRole("combobox", { name: "Operation type" }),
        "repot",
      );
      await user.click(Testing.screen.getByRole("button", { name: "Edit Perlite" }));
      await user.click(Testing.screen.getByRole("button", { name: "Archive" }));
      const warning = Testing.screen.getByRole("alertdialog");
      await user.click(
        Testing.within(warning).getByRole("button", { name: "Archive permanently" }),
      );

      await Testing.waitFor(() => {
        Vitest.expect(
          Testing.screen.queryByRole("dialog", { name: "Substrate component editor" }),
        ).toBeNull();
      });
      Vitest.expect(Testing.screen.queryByRole("alertdialog")).toBeNull();
      Vitest.expect(Testing.screen.getByRole("dialog", { name: "Operation editor" })).toBe(
        operation,
      );
    },
  );

  Vitest.it("should cancel archiving a pesticide and restore focus without writing", async () => {
    const user = userEvent.setup();
    const neemId = Journal.parsePesticideId("00000000-0000-4000-8001-000000000003");
    const neem = {
      id: neemId,
      data: {
        name: Journal.parsePesticideName("Neem oil"),
        type: "insecticide" as const,
        maybeInfo: null,
      },
      status: "active" as const,
    };
    const archivePesticide = Vitest.vi.fn(() =>
      Promise.resolve({
        kind: "archived" as const,
        entry: { ...neem, status: "archived" as const },
      }),
    );
    const journal = {
      ...JournalFixtures.buildJournal({
        getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
        attentionProjection: unavailableFicusAttention,
        getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
        getPesticidesResult: { kind: "read", entries: [neem] },
      }),
      archivePesticide,
    };
    Testing.render(() => (
      <App
        plants={journal}
        operations={journal}
        attention={journal}
        substrates={journal}
        pesticideCatalog={journal}
        photos={JournalFixtures.noopPhotoClient}
      />
    ));
    await Testing.screen.findByRole("article", { name: "Fern" });

    await user.click(Testing.screen.getByRole("button", { name: "Log operation for Fern" }));
    await user.click(Testing.screen.getByRole("checkbox", { name: "Pesticide" }));
    await user.click(Testing.screen.getByRole("button", { name: "Edit Neem oil" }));
    const archiveControl = Testing.screen.getByRole("button", { name: "Archive" });
    await user.click(archiveControl);
    const warning = Testing.screen.getByRole("alertdialog");
    await user.click(Testing.within(warning).getByRole("button", { name: "Cancel" }));

    Vitest.expect(archivePesticide).not.toHaveBeenCalled();
    await Testing.waitFor(() => {
      Vitest.expect(archiveControl).toHaveFocus();
    });
    Vitest.expect(
      Testing.screen.getByRole("dialog", { name: "Pesticide editor" }),
    ).toBeInTheDocument();
    Vitest.expect(Testing.screen.queryByRole("alertdialog")).toBeNull();
  });

  Vitest.it(
    "should cancel archiving a substrate component and restore focus without writing",
    async () => {
      const user = userEvent.setup();
      const archivedComponents: Journal.SubstrateComponentId[] = [];
      const journal = JournalFixtures.buildJournal({
        getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
        attentionProjection: unavailableFicusAttention,
        getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
        archivedComponents,
      });
      Testing.render(() => (
        <App
          plants={journal}
          operations={journal}
          attention={journal}
          substrates={journal}
          pesticideCatalog={journal}
          photos={JournalFixtures.noopPhotoClient}
        />
      ));
      await Testing.screen.findByRole("article", { name: "Fern" });

      await user.click(Testing.screen.getByRole("button", { name: "Log operation for Fern" }));
      await user.selectOptions(
        Testing.screen.getByRole("combobox", { name: "Operation type" }),
        "repot",
      );
      await user.click(Testing.screen.getByRole("button", { name: "Edit Perlite" }));
      const archiveControl = Testing.screen.getByRole("button", { name: "Archive" });
      await user.click(archiveControl);
      const warning = Testing.screen.getByRole("alertdialog");
      await user.click(Testing.within(warning).getByRole("button", { name: "Cancel" }));

      await Testing.waitFor(() => {
        Vitest.expect(archiveControl).toHaveFocus();
      });
      Vitest.expect(
        Testing.screen.getByRole("dialog", { name: "Substrate component editor" }),
      ).toBeInTheDocument();
      Vitest.expect(Testing.screen.queryByRole("alertdialog")).toBeNull();
      Vitest.expect(archivedComponents).toEqual([]);
    },
  );

  Vitest.it(
    "should dismiss only the archive confirmation, not the pesticide editor, on Escape",
    async () => {
      const user = userEvent.setup();
      const neemId = Journal.parsePesticideId("00000000-0000-4000-8001-000000000003");
      const journal = JournalFixtures.buildJournal({
        getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
        attentionProjection: unavailableFicusAttention,
        getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
        getPesticidesResult: {
          kind: "read",
          entries: [
            {
              id: neemId,
              data: {
                name: Journal.parsePesticideName("Neem oil"),
                type: "insecticide",
                maybeInfo: null,
              },
              status: "active",
            },
          ],
        },
      });
      Testing.render(() => (
        <App
          plants={journal}
          operations={journal}
          attention={journal}
          substrates={journal}
          pesticideCatalog={journal}
          photos={JournalFixtures.noopPhotoClient}
        />
      ));
      await Testing.screen.findByRole("article", { name: "Fern" });

      await user.click(Testing.screen.getByRole("button", { name: "Log operation for Fern" }));
      await user.click(Testing.screen.getByRole("checkbox", { name: "Pesticide" }));
      await user.click(Testing.screen.getByRole("button", { name: "Edit Neem oil" }));
      await user.click(Testing.screen.getByRole("button", { name: "Archive" }));
      Vitest.expect(Testing.screen.getByRole("alertdialog")).toBeInTheDocument();

      await user.keyboard("{Escape}");

      Vitest.expect(Testing.screen.queryByRole("alertdialog")).toBeNull();
      Vitest.expect(
        Testing.screen.getByRole("dialog", { name: "Pesticide editor" }),
      ).toBeInTheDocument();
    },
  );

  Vitest.it(
    "should trap Tab and dismiss the operation's substrate editor one layer at a time",
    async () => {
      const user = userEvent.setup();
      const journal = JournalFixtures.buildJournal({
        getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
        attentionProjection: unavailableFicusAttention,
        getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
      });
      Testing.render(() => (
        <App
          plants={journal}
          operations={journal}
          attention={journal}
          substrates={journal}
          pesticideCatalog={journal}
          photos={JournalFixtures.noopPhotoClient}
        />
      ));
      await Testing.screen.findByRole("article", { name: "Fern" });

      await user.click(Testing.screen.getByRole("button", { name: "Log operation for Fern" }));
      await user.selectOptions(
        Testing.screen.getByRole("combobox", { name: "Operation type" }),
        "repot",
      );
      const opener = Testing.screen.getByRole("button", { name: "Edit Perlite" });
      await user.click(opener);
      const editor = Testing.screen.getByRole("dialog", { name: "Substrate component editor" });
      const fields = Testing.within(editor);
      const firstFocusable = fields.getByRole("button", { name: /collapse/i });
      const lastFocusable = fields.getByRole("button", { name: "Save" });
      await user.tab({ shift: true });
      Vitest.expect(lastFocusable).toHaveFocus();
      await user.tab();
      Vitest.expect(firstFocusable).toHaveFocus();
      await user.tab({ shift: true });
      Vitest.expect(lastFocusable).toHaveFocus();
      await user.click(fields.getByRole("button", { name: "Archive" }));
      Vitest.expect(Testing.screen.getByRole("alertdialog")).toBeInTheDocument();

      await user.keyboard("{Escape}");

      Vitest.expect(Testing.screen.queryByRole("alertdialog")).toBeNull();
      Vitest.expect(editor).toBeInTheDocument();
      await user.keyboard("{Escape}");
      await Testing.waitFor(() => {
        Vitest.expect(editor).not.toBeInTheDocument();
      });
      Vitest.expect(opener).toHaveFocus();
    },
  );

  Vitest.it(
    "should reorder plant cards when a pushed attention projection changes urgency",
    async () => {
      const user = userEvent.setup();
      const ficusPlant = JournalFixtures.buildFicus();
      const monsteraPlant = JournalFixtures.buildMonstera();
      const ficusUrgentAttention: Journal.AttentionSample = {
        plant: ficusPlant.id,
        watering: {
          kind: "redAlert",
          sampleCount: Journal.parseNonNegativeInt(5),
          averageInterval: Journal.parseMilliseconds("86400000"),
          elapsed: Journal.parseMilliseconds("176400000"),
        },
      };
      const monsteraCurrentAttention: Journal.AttentionSample = {
        plant: monsteraPlant.id,
        watering: {
          kind: "current",
          sampleCount: Journal.parseNonNegativeInt(5),
          averageInterval: Journal.parseMilliseconds("86400000"),
          elapsed: Journal.parseMilliseconds("43200000"),
        },
      };
      const initialAttention: Journal.AttentionProjection = {
        measuredAt: Journal.parseInstant("2026-01-01T00:00:00Z"),
        plants: [ficusUrgentAttention, monsteraCurrentAttention],
      };
      const ficusCurrentAttention: Journal.AttentionSample = {
        plant: ficusPlant.id,
        watering: {
          kind: "current",
          sampleCount: Journal.parseNonNegativeInt(5),
          averageInterval: Journal.parseMilliseconds("86400000"),
          elapsed: Journal.parseMilliseconds("43200000"),
        },
      };
      const monsteraUrgentAttention: Journal.AttentionSample = {
        plant: monsteraPlant.id,
        watering: {
          kind: "redAlert",
          sampleCount: Journal.parseNonNegativeInt(5),
          averageInterval: Journal.parseMilliseconds("86400000"),
          elapsed: Journal.parseMilliseconds("176400000"),
        },
      };
      const reorderedAttention: Journal.AttentionProjection = {
        measuredAt: Journal.parseInstant("2026-01-02T00:00:00Z"),
        plants: [monsteraUrgentAttention, ficusCurrentAttention],
      };
      const journal = JournalFixtures.buildJournal({
        attentionProjection: initialAttention,
        getOperationsByPlantId: {
          p1: [
            JournalFixtures.buildOperationsReadResult(),
            JournalFixtures.buildOperationsReadResult([
              JournalFixtures.buildCareOperation({
                id: "new",
                date: "2026-05-05T00:00:00Z",
                moisture: "wet",
              }),
            ]),
          ],
          p2: [
            JournalFixtures.buildOperationsReadResult(),
            JournalFixtures.buildOperationsReadResult(),
          ],
        },
        logOperationResult: { kind: "logged", id: Journal.parseOperationId("new") },
      });
      Testing.render(() => (
        <App
          plants={journal}
          operations={journal}
          attention={journal}
          substrates={journal}
          pesticideCatalog={journal}
          photos={JournalFixtures.noopPhotoClient}
        />
      ));

      const initialArticles = await Testing.screen.findAllByRole("article");
      Vitest.expect(initialArticles.map((article) => article.getAttribute("aria-label"))).toEqual([
        "Fern",
        "Monstera deliciosa",
      ]);

      await user.click(Testing.screen.getByRole("button", { name: "Log operation for Fern" }));
      await user.click(Testing.screen.getByRole("button", { name: "Save operation" }));
      await Testing.waitFor(() => {
        Vitest.expect(Testing.screen.queryByRole("dialog")).not.toBeInTheDocument();
      });

      journal.pushAttention(reorderedAttention);

      await Testing.waitFor(() => {
        const updatedArticles = Testing.screen.getAllByRole("article");
        Vitest.expect(updatedArticles.map((article) => article.getAttribute("aria-label"))).toEqual(
          ["Monstera deliciosa", "Fern"],
        );
      });
    },
  );

  Vitest.it("should keep the substrate editor open when a component save fails", async () => {
    const user = userEvent.setup();
    const cases = [
      {
        journalOpts: {
          componentAddResult: { kind: "addFailed" as const, reason: new Error("offline") },
        },
        openEditor: async () => {
          await user.click(Testing.screen.getByRole("button", { name: "Define new component" }));
          await user.type(Testing.screen.getByRole("textbox", { name: "Name" }), "Pumice");
        },
      },
      {
        journalOpts: {
          componentEditResult: { kind: "editFailed" as const, reason: new Error("offline") },
        },
        openEditor: async () => {
          await user.click(Testing.screen.getByRole("button", { name: "Edit Perlite" }));
          const name = Testing.screen.getByRole("textbox", { name: "Name" });
          await user.clear(name);
          await user.type(name, "Fine perlite");
        },
      },
    ];
    for (const { journalOpts, openEditor } of cases) {
      const journal = JournalFixtures.buildJournal({
        getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
        attentionProjection: unavailableFicusAttention,
        getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
        ...journalOpts,
      });
      const view = Testing.render(() => (
        <App
          plants={journal}
          operations={journal}
          attention={journal}
          substrates={journal}
          pesticideCatalog={journal}
          photos={JournalFixtures.noopPhotoClient}
        />
      ));
      await Testing.screen.findByRole("article", { name: "Fern" });
      await user.click(Testing.screen.getByRole("button", { name: "Log operation for Fern" }));
      await user.selectOptions(
        Testing.screen.getByRole("combobox", { name: "Operation type" }),
        "repot",
      );
      await openEditor();
      await user.click(Testing.screen.getByRole("button", { name: "Save" }));
      Vitest.expect(
        await Testing.screen.findByText("The substrate component could not be saved."),
      ).toBeInTheDocument();
      Vitest.expect(
        Testing.screen.getByRole("dialog", { name: "Substrate component editor" }),
      ).toBeInTheDocument();
      view.unmount();
    }
  });

  Vitest.it("should keep the pesticide editor open when a pesticide save fails", async () => {
    const user = userEvent.setup();
    const neemId = Journal.parsePesticideId("00000000-0000-4000-8001-000000000003");
    const cases = [
      {
        journalOpts: {
          getPesticidesResult: { kind: "read" as const, entries: [] },
          pesticideAddResult: { kind: "addFailed" as const, reason: new Error("offline") },
        },
        openEditor: async () => {
          await user.click(Testing.screen.getByRole("button", { name: "Define new pesticide" }));
          await user.type(Testing.screen.getByRole("textbox", { name: "Name" }), "Neem oil");
        },
      },
      {
        journalOpts: {
          getPesticidesResult: {
            kind: "read" as const,
            entries: [
              {
                id: neemId,
                data: {
                  name: Journal.parsePesticideName("Neem oil"),
                  type: "insecticide" as const,
                  maybeInfo: null,
                },
                status: "active" as const,
              },
            ],
          },
          pesticideEditResult: { kind: "editFailed" as const, reason: new Error("offline") },
        },
        openEditor: async () => {
          await user.click(Testing.screen.getByRole("button", { name: "Edit Neem oil" }));
          const name = Testing.screen.getByRole("textbox", { name: "Name" });
          await user.clear(name);
          await user.type(name, "Neem concentrate");
        },
      },
    ];
    for (const { journalOpts, openEditor } of cases) {
      const journal = JournalFixtures.buildJournal({
        getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
        attentionProjection: unavailableFicusAttention,
        getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
        ...journalOpts,
      });
      const view = Testing.render(() => (
        <App
          plants={journal}
          operations={journal}
          attention={journal}
          substrates={journal}
          pesticideCatalog={journal}
          photos={JournalFixtures.noopPhotoClient}
        />
      ));
      await Testing.screen.findByRole("article", { name: "Fern" });
      await user.click(Testing.screen.getByRole("button", { name: "Log operation for Fern" }));
      await user.click(Testing.screen.getByRole("checkbox", { name: "Pesticide" }));
      await openEditor();
      await user.click(Testing.screen.getByRole("button", { name: "Save" }));
      Vitest.expect(
        await Testing.screen.findByText("The pesticide could not be saved."),
      ).toBeInTheDocument();
      Vitest.expect(
        Testing.screen.getByRole("dialog", { name: "Pesticide editor" }),
      ).toBeInTheDocument();
      view.unmount();
    }
  });
});
