import * as Journal from "../../src/domain/Journal";
import * as Testing from "@solidjs/testing-library";
import userEvent from "@testing-library/user-event";
import * as Vitest from "vitest";
import { App } from "../../src/app/App";
import { parseInstant, parsePesticideId, parsePesticideName } from "../../src/domain/Journal";
import type { AttentionProjection } from "../../src/domain/Journal";
import {
  buildJournal,
  buildFicus,
  noopPhotoClient,
  buildOperationsReadResult,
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

const neemId = parsePesticideId("00000000-0000-4000-8001-000000000003");
const pesticides = [
  {
    id: neemId,
    data: {
      name: parsePesticideName("Neem oil"),
      type: "insecticide" as const,
      maybeInfo: null,
    },
    status: "active" as const,
  },
];

const openPesticideArchiveConfirmation = async (user: ReturnType<typeof userEvent.setup>) => {
  await user.click(Testing.screen.getByRole("button", { name: "Log operation for Fern" }));
  await user.click(Testing.screen.getByRole("checkbox", { name: "Pesticide" }));
  await user.click(Testing.screen.getByRole("button", { name: "Edit Neem oil" }));
  await user.click(Testing.screen.getByRole("button", { name: "Archive" }));
  const warning = Testing.screen.getByRole("alertdialog");
  await user.click(Testing.within(warning).getByRole("button", { name: "Archive permanently" }));
};

const openSubstrateArchiveConfirmation = async (user: ReturnType<typeof userEvent.setup>) => {
  await user.click(Testing.screen.getByRole("button", { name: "Log operation for Fern" }));
  await user.selectOptions(
    Testing.screen.getByRole("combobox", { name: "Operation type" }),
    "repot",
  );
  await user.click(Testing.screen.getByRole("button", { name: "Edit Perlite" }));
  await user.click(Testing.screen.getByRole("button", { name: "Archive" }));
  const warning = Testing.screen.getByRole("alertdialog");
  await user.click(Testing.within(warning).getByRole("button", { name: "Archive permanently" }));
};

Vitest.describe("catalog archive failures", () => {
  Vitest.it("should report a pesticide archive failure without showing its reason", async () => {
    const cases = [
      {
        makeJournal: () =>
          buildJournal({
            getPlantsResults: [{ kind: "read", plants: [buildFicus()] }],
            attentionProjection: unavailableFicusAttention,
            getOperationsByPlantId: { p1: [buildOperationsReadResult()] },
            getPesticidesResult: { kind: "read" as const, entries: pesticides },
            pesticideArchiveResult: { kind: "pesticideMissing" as const },
          }),
        message: "This pesticide no longer exists.",
      },
      {
        makeJournal: () =>
          buildJournal({
            getPlantsResults: [{ kind: "read", plants: [buildFicus()] }],
            attentionProjection: unavailableFicusAttention,
            getOperationsByPlantId: { p1: [buildOperationsReadResult()] },
            getPesticidesResult: { kind: "read" as const, entries: pesticides },
            pesticideArchiveResult: { kind: "alreadyArchived" as const },
          }),
        message: "This pesticide was already archived.",
      },
      {
        makeJournal: () =>
          buildJournal({
            getPlantsResults: [{ kind: "read", plants: [buildFicus()] }],
            attentionProjection: unavailableFicusAttention,
            getOperationsByPlantId: { p1: [buildOperationsReadResult()] },
            getPesticidesResult: { kind: "read" as const, entries: pesticides },
            pesticideArchiveResult: {
              kind: "archiveFailed" as const,
              reason: new Error("private details"),
            },
          }),
        message: "The pesticide could not be archived.",
      },
      {
        makeJournal: () => ({
          ...buildJournal({
            getPlantsResults: [{ kind: "read", plants: [buildFicus()] }],
            attentionProjection: unavailableFicusAttention,
            getOperationsByPlantId: { p1: [buildOperationsReadResult()] },
            getPesticidesResult: { kind: "read" as const, entries: pesticides },
          }),
          archivePesticide: () => Promise.reject(new Error("private details")),
        }),
        message: "The pesticide could not be archived.",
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
      await Testing.screen.findByRole("article", { name: "Fern" });

      const user = userEvent.setup();
      await openPesticideArchiveConfirmation(user);

      const alert = await Testing.screen.findByRole("alert");

      Vitest.expect(alert).toHaveTextContent(message);
      Vitest.expect(
        Testing.screen.getByRole("dialog", { name: "Pesticide editor" }),
      ).toBeInTheDocument();
      Vitest.expect(Testing.screen.queryByText("private details")).toBeNull();
      view.unmount();
    }
  });

  Vitest.it(
    "should report a substrate component archive failure without showing its reason",
    async () => {
      const cases = [
        {
          makeJournal: () =>
            buildJournal({
              getPlantsResults: [{ kind: "read", plants: [buildFicus()] }],
              attentionProjection: unavailableFicusAttention,
              getOperationsByPlantId: { p1: [buildOperationsReadResult()] },
              componentArchiveResult: { kind: "componentMissing" as const },
            }),
          message: "This substrate component no longer exists.",
        },
        {
          makeJournal: () =>
            buildJournal({
              getPlantsResults: [{ kind: "read", plants: [buildFicus()] }],
              attentionProjection: unavailableFicusAttention,
              getOperationsByPlantId: { p1: [buildOperationsReadResult()] },
              componentArchiveResult: { kind: "alreadyArchived" as const },
            }),
          message: "This substrate component was already archived.",
        },
        {
          makeJournal: () =>
            buildJournal({
              getPlantsResults: [{ kind: "read", plants: [buildFicus()] }],
              attentionProjection: unavailableFicusAttention,
              getOperationsByPlantId: { p1: [buildOperationsReadResult()] },
              componentArchiveResult: {
                kind: "archiveFailed" as const,
                reason: new Error("private details"),
              },
            }),
          message: "The substrate component could not be archived.",
        },
        {
          makeJournal: () => ({
            ...buildJournal({
              getPlantsResults: [{ kind: "read", plants: [buildFicus()] }],
              attentionProjection: unavailableFicusAttention,
              getOperationsByPlantId: { p1: [buildOperationsReadResult()] },
            }),
            archiveSubstrateComponent: () => Promise.reject(new Error("private details")),
          }),
          message: "The substrate component could not be archived.",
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
        await Testing.screen.findByRole("article", { name: "Fern" });

        const user = userEvent.setup();
        await openSubstrateArchiveConfirmation(user);

        const alert = await Testing.screen.findByRole("alert");

        Vitest.expect(alert).toHaveTextContent(message);
        Vitest.expect(
          Testing.screen.getByRole("dialog", { name: "Substrate component editor" }),
        ).toBeInTheDocument();
        Vitest.expect(Testing.screen.queryByText("private details")).toBeNull();
        view.unmount();
      }
    },
  );
});
