import * as Testing from "@solidjs/testing-library";
import userEvent from "@testing-library/user-event";
import { describe, expect, it, vi } from "vitest";
import { App } from "../../src/app/App";
import { makeHttpSubstrateClient } from "../../src/adapters/http/HttpSubstrateClient";
import {
  parseInstant,
  parseMilliseconds,
  parseNickname,
  parsePesticideName,
  parsePesticideId,
  parsePlantId,
} from "../../src/domain/Journal";
import * as Journal from "../../src/domain/Journal";
import type { FeedEvent } from "../../src/domain/PlantAttention";
import type {
  GetOperationsResult,
  GetPlantsResult,
  OperationWindow,
  AttentionSample,
  PlantId,
  NewPlantDetails,
} from "../../src/domain/Journal";
import * as JournalFixtures from "./JournalTestSupport";
import { buildJsonResponse, stubHttpResponses } from "../adapters/http/HttpTestSupport";

const { render, screen, waitFor, within } = Testing;

const unavailableFicusAttention: Journal.AttentionProjection = {
  measuredAt: parseInstant("2026-01-01T00:00:00Z"),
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

const renderJournal = (journal: ReturnType<typeof JournalFixtures.buildJournal>) =>
  render(() => (
    <App
      plants={journal}
      operations={journal}
      attention={journal}
      substrates={journal}
      pesticideCatalog={journal}
      photos={JournalFixtures.noopPhotoClient}
    />
  ));

describe("browsing the journal", () => {
  it("should show each plant with its three most recent operations, oldest first", async () => {
    const user = userEvent.setup();
    const neemId = parsePesticideId("00000000-0000-4000-8001-000000000003");
    const pesticides = new Set([neemId]);
    const actions = new Set(["watered", "pesticide"] as const);
    const treated = JournalFixtures.buildCareOperation({
      id: "o4",
      date: "2026-04-04T22:30:00Z",
      moisture: "wet",
      maybeNote: "Recovered",
      actions,
      pesticides,
    });
    const moderateCare = JournalFixtures.buildCareOperation({
      id: "o2",
      date: "2026-02-02T00:00:00Z",
      moisture: "moderatePlus",
      actions: new Set(),
    });
    const repot = JournalFixtures.buildRepotOperation("o3", "2026-03-03T00:00:00Z");
    const pesticideCatalog = [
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
    const operationWindows: {
      plantId: PlantId;
      window: OperationWindow;
    }[] = [];
    const monsteraUnavailableAttention: AttentionSample = {
      plant: JournalFixtures.buildMonstera().id,
      watering: {
        kind: "unavailable",
        sampleCount: Journal.parseNonNegativeInt(0),
        maybeElapsed: null,
      },
    };
    const ficusRedAlertAttention: AttentionSample = {
      plant: JournalFixtures.buildFicus().id,
      watering: {
        kind: "redAlert",
        sampleCount: Journal.parseNonNegativeInt(5),
        averageInterval: parseMilliseconds("86400000"),
        elapsed: parseMilliseconds("176400000"),
      },
    };
    const browsingAttention: Journal.AttentionProjection = {
      measuredAt: parseInstant("2026-01-01T00:00:00Z"),
      plants: [monsteraUnavailableAttention, ficusRedAlertAttention],
    };
    const journal = JournalFixtures.buildJournal({
      attentionProjection: browsingAttention,
      getPlantsResults: [
        { kind: "read", plants: [JournalFixtures.buildMonstera(), JournalFixtures.buildFicus()] },
      ],
      getOperationsByPlantId: {
        p1: [JournalFixtures.buildOperationsReadResult([treated, repot, moderateCare], true)],
        p2: [JournalFixtures.buildOperationsReadResult()],
      },
      getPesticidesResult: { kind: "read", entries: pesticideCatalog },
      operationWindows,
    });

    renderJournal(journal);

    const card = await screen.findByRole("article", { name: "Fern" });
    expect(within(card).getByText("Ficus lyrata")).toBeInTheDocument();
    expect(within(card).getByText("Balcony")).toBeInTheDocument();
    const [perliteInSummary] = within(card).getAllByText("Perlite 100%");
    expect(perliteInSummary).toBeInTheDocument();
    expect(within(card).getByRole("list", { name: "Recent operations" })).toBeInTheDocument();
    const renderedOperations = within(card).getAllByRole("listitem");
    expect(renderedOperations.map((operation) => operation.textContent)).toEqual([
      "2nd of February02.02CareMoistureModerate +ActionsNone recorded",
      "3rd of March03.03RepotSubstratePerlite 100%",
      "5th of April05.04CareMoistureWetActionsNeem oilWatered, PesticidePesticidesNeem oilRecovered",
    ]);
    const recentDate = within(card).getByText("5th of April").closest("time");
    expect(recentDate).toHaveAttribute("datetime", "2026-04-04T22:30:00Z");
    const plantNames = screen
      .getAllByRole("article")
      .map((article) => article.getAttribute("aria-label"));
    expect(plantNames).toEqual(["Monstera deliciosa", "Fern"]);
    expect(operationWindows).toEqual([
      { plantId: "p2", window: { offset: 0, size: 3 } },
      { plantId: "p1", window: { offset: 0, size: 3 } },
    ]);
    const emptyCard = screen.getByRole("article", { name: "Monstera deliciosa" });
    expect(within(emptyCard).getByText("No operations yet.")).toBeInTheDocument();

    await user.click(within(card).getByRole("button", { name: "Show operation history" }));
    const history = await within(card).findByRole("table");
    expect(operationWindows.at(-1)).toEqual({
      plantId: "p1",
      window: { offset: 3, size: 10 },
    });
    await user.click(
      within(history).getByRole("button", {
        name: "Edit historical care operation 1 from 05.04.2026",
      }),
    );
    expect(screen.getByRole("dialog", { name: "Operation editor" })).toBeInTheDocument();
  });

  it("should load the journal when the server returns a blank substrate component name", async () => {
    const catalog = [
      {
        id: "00000000-0000-4000-8000-000000000003",
        data: { name: "", info: "" },
        status: "active",
      },
    ];
    const substrates = makeHttpSubstrateClient(stubHttpResponses([buildJsonResponse(catalog)]));
    const journal = JournalFixtures.buildJournal({
      getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
      attentionProjection: unavailableFicusAttention,
      getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
    });

    renderJournal({
      ...journal,
      getSubstrateComponents: () => substrates.getSubstrateComponents(),
    });

    expect(await screen.findByRole("article", { name: "Fern" })).toBeVisible();
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
  });

  it("reports a garden load failure when dormancy history cannot be read", async () => {
    const journal = {
      ...JournalFixtures.buildJournal({
        getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
      }),
      getDormancy: () =>
        Promise.resolve({ kind: "readFailed" as const, reason: new Error("offline") }),
    };
    renderJournal(journal);
    expect(await screen.findByRole("alert")).toHaveTextContent("The journal could not be loaded.");
  });

  it.each([
    { kind: "read", periods: [] },
    { kind: "readFailed", reason: new Error("offline") },
  ] satisfies Journal.GetDormancyResult[])(
    "keeps a dormancy save after an older $kind read",
    async (staleRead) => {
      const user = userEvent.setup();
      const base = JournalFixtures.buildJournal({
        getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
        attentionProjection: unavailableFicusAttention,
        getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
      });
      let resolveOperations!: (result: GetOperationsResult) => void;
      const operationRead = new Promise<GetOperationsResult>((resolve) => {
        resolveOperations = resolve;
      });
      const getOperations = vi.fn((id: PlantId, window: OperationWindow) =>
        base.getOperations(id, window),
      );
      const getDormancy = vi.fn((id: PlantId) => base.getDormancy(id));
      const journal = {
        ...base,
        getOperations,
        getDormancy,
        editPlant: () => Promise.resolve({ kind: "edited" as const }),
        editDormancy: () =>
          Promise.resolve({
            kind: "edited" as const,
            periods: [
              {
                id: Journal.parseDormancyPeriodId("winter"),
                startedAt: Journal.parseCalendarDate("2026-03-01"),
                endedAt: null,
              },
            ],
          }),
      };
      renderJournal(journal);
      const edit = await screen.findByRole("button", { name: "Edit Fern" });
      getOperations.mockReturnValueOnce(operationRead);
      getDormancy.mockResolvedValueOnce(staleRead);
      await user.click(edit);
      const editor = () => within(screen.getByRole("dialog", { name: "Plant editor" }));
      await user.click(editor().getByRole("button", { name: "Save" }));
      await waitFor(() => {
        expect(getDormancy).toHaveBeenCalledTimes(2);
      });
      await user.click(edit);
      await user.click(editor().getByRole("button", { name: "Dormancy" }));
      const dormancy = within(screen.getByRole("dialog", { name: "Dormancy" }));
      await user.click(dormancy.getByRole("button", { name: "Start dormancy" }));
      await user.click(
        within(screen.getByRole("alertdialog")).getByRole("button", { name: "Start dormancy" }),
      );
      await dormancy.findByRole("button", { name: "End dormancy" });
      resolveOperations(JournalFixtures.buildOperationsReadResult());
      await user.click(dormancy.getByRole("button", { name: "Cancel" }));
      await waitFor(() => {
        expect(editor().getByRole("button", { name: "Dormancy" })).toHaveFocus();
      });
      await user.click(editor().getByRole("button", { name: "Collapse plant editor" }));
      await waitFor(() => {
        expect(edit).toHaveFocus();
      });
      expect(screen.getByLabelText("Dormant")).toBeInTheDocument();
    },
  );

  it("lists dormant plants last without an attention projection", async () => {
    const journal = {
      ...JournalFixtures.buildJournal({
        getPlantsResults: [
          { kind: "read", plants: [JournalFixtures.buildFicus(), JournalFixtures.buildMonstera()] },
        ],
        getOperationsByPlantId: {
          p1: [JournalFixtures.buildOperationsReadResult()],
          p2: [JournalFixtures.buildOperationsReadResult()],
        },
      }),
      getDormancy: (id: PlantId): Promise<Journal.GetDormancyResult> =>
        Promise.resolve({
          kind: "read",
          periods:
            id === JournalFixtures.buildFicus().id
              ? [
                  {
                    id: Journal.parseDormancyPeriodId("winter"),
                    startedAt: Journal.parseCalendarDate("2026-03-01"),
                    endedAt: null,
                  },
                ]
              : [],
        }),
    };
    renderJournal(journal);
    const cards = await screen.findAllByRole("article");
    expect(cards.map((card) => card.getAttribute("aria-label"))).toEqual([
      "Monstera deliciosa",
      "Fern",
    ]);
  });

  it("uses saved dormancy immediately and keeps an invalid correction in the editor", async () => {
    const user = userEvent.setup();
    const period = {
      id: Journal.parseDormancyPeriodId("winter"),
      startedAt: Journal.parseCalendarDate("2026-03-01"),
      endedAt: null,
    };
    const journal = {
      ...JournalFixtures.buildJournal({
        attentionProjection: {
          ...unavailableFicusAttention,
          plants: [
            ...unavailableFicusAttention.plants,
            {
              plant: JournalFixtures.buildMonstera().id,
              watering: {
                kind: "unavailable",
                sampleCount: Journal.parseNonNegativeInt(0),
                maybeElapsed: null,
              },
            },
          ],
        },
        getPlantsResults: [
          { kind: "read", plants: [JournalFixtures.buildFicus(), JournalFixtures.buildMonstera()] },
        ],
        getOperationsByPlantId: {
          p1: [JournalFixtures.buildOperationsReadResult()],
          p2: [JournalFixtures.buildOperationsReadResult()],
        },
      }),
      editDormancy: vi.fn(
        (_plant: PlantId, edit: Journal.DormancyEdit): Promise<Journal.EditDormancyResult> => {
          switch (edit.kind) {
            case "start":
              return Promise.resolve({ kind: "edited", periods: [period] });
            case "end":
              return Promise.resolve({
                kind: "edited",
                periods: [{ ...period, endedAt: Journal.parseCalendarDate("2026-11-28") }],
              });
            case "correctDates":
              return Promise.resolve({ kind: "invalid" });
          }
        },
      ),
    };
    renderJournal(journal);
    const plantOrder = () =>
      screen.getAllByRole("article").map((card) => card.getAttribute("aria-label"));
    await user.click(await screen.findByRole("button", { name: "Edit Fern" }));
    expect(plantOrder()).toEqual(["Fern", "Monstera deliciosa"]);
    const editor = screen.getByRole("dialog", { name: "Plant editor" });
    const plantFields = within(editor);
    const launcher = plantFields.getByRole("button", { name: "Dormancy" });
    expect(launcher.parentElement).toBe(
      plantFields.getByRole("button", { name: "Save" }).parentElement,
    );
    expect(launcher.parentElement).toBe(
      plantFields.getByRole("button", { name: "Move to cemetery" }).parentElement,
    );
    const nicknameInput = plantFields.getByLabelText("Nickname (optional)");
    await user.clear(nicknameInput);
    await user.type(nicknameInput, "Unsaved nickname");
    await user.click(launcher);
    const panel = screen.getByRole("dialog", { name: "Dormancy" });
    const fields = within(panel);
    expect(fields.getByText("No dormancy periods yet.")).toBeVisible();
    expect(fields.getByRole("button", { name: "Save" })).toBeDisabled();
    const start = fields.getByRole("button", { name: "Start dormancy" });
    await user.click(start);
    await user.keyboard("{Escape}");
    await waitFor(() => {
      expect(start).toHaveFocus();
    });
    expect(journal.editDormancy).not.toHaveBeenCalled();
    let resolveStart!: (result: Journal.EditDormancyResult) => void;
    journal.editDormancy.mockReturnValueOnce(
      new Promise((resolve) => {
        resolveStart = resolve;
      }),
    );
    await user.click(start);
    const confirmStart = within(screen.getByRole("alertdialog")).getByRole("button", {
      name: "Start dormancy",
    });
    vi.setSystemTime(new Date("2026-11-28T08:25:30.123Z"));
    try {
      await user.click(confirmStart);
      expect(journal.editDormancy).toHaveBeenCalledExactlyOnceWith("p1", {
        kind: "start",
      });
    } finally {
      vi.useRealTimers();
    }
    expect(confirmStart).toBeDisabled();
    resolveStart({ kind: "edited", periods: [period] });
    await fields.findByRole("button", { name: "End dormancy" });
    expect(plantOrder()).toEqual(["Monstera deliciosa", "Fern"]);
    const dormant = screen.getByRole("complementary", { name: "Dormant" });
    expect(within(dormant).getByRole("img", { name: "Dormancy icon" })).toBeVisible();
    expect(dormant).toHaveTextContent(/\d+ days/);
    expect(
      screen.queryByRole("button", { name: "Watering attention details for Fern" }),
    ).toBeNull();
    const history = fields;
    expect(history.getByText("Ongoing")).toBeVisible();
    await user.clear(history.getByLabelText("Start", { exact: true }));
    await user.type(history.getByLabelText("Start", { exact: true }), "10000-01-01");
    await user.click(history.getByRole("button", { name: "Save" }));
    expect(await history.findByRole("alert")).toHaveTextContent("Enter a valid");
    await user.clear(history.getByLabelText("Start", { exact: true }));
    await user.type(history.getByLabelText("Start", { exact: true }), "2026-01-01");
    await user.click(history.getByRole("button", { name: "Save" }));
    expect(await history.findByRole("alert")).toHaveTextContent("Dates must be in order");
    expect(history.getByLabelText("Start", { exact: true })).toHaveValue("2026-01-01");
    await user.click(history.getByRole("button", { name: "End dormancy" }));
    const ending = within(screen.getByRole("alertdialog"));
    const confirmEnd = ending.getByRole("button", { name: "End dormancy" });
    journal.editDormancy.mockResolvedValueOnce({ kind: "invalid" });
    await user.click(confirmEnd);
    expect(await ending.findByRole("alert")).toHaveTextContent("Dormancy could not be changed");
    await user.click(confirmEnd);
    const endDate = await history.findByLabelText("End", { exact: true });
    expect(plantOrder()).toEqual(["Fern", "Monstera deliciosa"]);
    const startDate = history.getByLabelText("Start", { exact: true });
    expect(startDate.closest("li")).toBe(endDate.closest("li"));
    expect(startDate.closest("li")).toHaveTextContent(/^→$/);
    expect(startDate).toHaveAttribute("type", "date");
    expect(endDate).toHaveAttribute("type", "date");
    expect(startDate).toHaveValue("2026-01-01");
    expect(screen.queryByLabelText("Dormant")).toBeNull();
    expect(screen.queryByRole("img", { name: /dorman/i })).not.toBeInTheDocument();
    expect(
      screen.getByRole("button", { name: "Watering attention details for Fern" }),
    ).toBeVisible();
    const closed = history;
    await user.clear(endDate);
    await user.click(closed.getByRole("button", { name: "Save" }));
    expect(await closed.findByRole("alert")).toHaveTextContent("Enter a valid");
    await user.type(endDate, "2026-03-03");
    journal.editDormancy.mockResolvedValueOnce({ kind: "plantMissing" });
    await user.click(closed.getByRole("button", { name: "Save" }));
    expect(await closed.findByRole("alert")).toHaveTextContent("This plant no longer exists.");
    journal.editDormancy.mockRejectedValueOnce(new Error("offline"));
    await user.click(closed.getByRole("button", { name: "Save" }));
    await waitFor(() => {
      expect(closed.getByRole("alert")).toHaveTextContent("Dormancy could not be saved.");
    });
    await user.click(closed.getByRole("button", { name: "Cancel" }));
    await waitFor(() => {
      expect(launcher).toHaveFocus();
    });
    expect(nicknameInput).toHaveValue("Unsaved nickname");
    await user.click(launcher);
    expect(screen.getByLabelText("Start", { exact: true })).not.toHaveValue("2026-01-01");
    await user.click(screen.getByRole("button", { name: "Collapse dormancy editor" }));
    await waitFor(() => {
      expect(launcher).toHaveFocus();
    });
  });

  it("shows only the latest ten periods, newest end first, and saves changed dates together", async () => {
    const user = userEvent.setup();
    const ongoing = {
      id: Journal.parseDormancyPeriodId("ongoing"),
      startedAt: Journal.parseCalendarDate("2025-12-01"),
      endedAt: null,
    };
    const periods = Array.from({ length: 11 }, (_, i) => ({
      id: Journal.parseDormancyPeriodId(`period-${String(i)}`),
      startedAt: Journal.parseCalendarDate(`2025-${String(i + 1).padStart(2, "0")}-01`),
      endedAt: Journal.parseCalendarDate(`2025-${String(i + 1).padStart(2, "0")}-02`),
    }));
    const journal = {
      ...JournalFixtures.buildJournal({
        getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
        attentionProjection: unavailableFicusAttention,
        getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
      }),
      getDormancy: () => Promise.resolve({ kind: "read" as const, periods: [...periods, ongoing] }),
      editDormancy: vi.fn(() =>
        Promise.resolve({ kind: "edited" as const, periods: [...periods, ongoing] }),
      ),
    };
    renderJournal(journal);
    await user.click(await screen.findByRole("button", { name: "Edit Fern" }));
    const launcher = screen.getByRole("button", { name: "Dormancy" });
    await user.click(launcher);
    const initial = within(screen.getByRole("dialog", { name: "Dormancy" }));
    const firstStart = initial.getAllByLabelText<HTMLInputElement>("Start", { exact: true })[0];
    if (firstStart === undefined) throw new Error("Expected an editable start date");
    const original = firstStart.value;
    await user.clear(firstStart);
    await user.type(firstStart, "2025-11-30");
    await user.clear(firstStart);
    await user.type(firstStart, original);
    await user.click(initial.getByRole("button", { name: "Save" }));
    await waitFor(() => {
      expect(launcher).toHaveFocus();
    });
    expect(journal.editDormancy).not.toHaveBeenCalled();
    await user.click(launcher);
    const history = within(screen.getByRole("dialog", { name: "Dormancy" }));
    const starts = history.getAllByLabelText("Start", { exact: true });
    const ends = history.getAllByLabelText<HTMLInputElement>("End", { exact: true });
    expect(starts).toHaveLength(10);
    expect(history.getAllByRole("listitem")[0]).toHaveTextContent("Ongoing");
    expect(ends.map((end) => end.value)).toEqual(
      Array.from({ length: 9 }, (_, i) => `2025-${String(11 - i).padStart(2, "0")}-02`),
    );
    const newestStart = starts[1];
    const oldestEnd = ends[8];
    if (newestStart === undefined || oldestEnd === undefined)
      throw new Error("Expected editable dates for ten periods");
    await user.clear(newestStart);
    await user.type(newestStart, "2025-10-31");
    await user.clear(oldestEnd);
    await user.type(oldestEnd, "2025-03-03");
    const closed = { ...ongoing, endedAt: Journal.parseCalendarDate("2025-12-02") };
    journal.editDormancy.mockResolvedValueOnce({ kind: "edited", periods: [...periods, closed] });
    await user.click(history.getByRole("button", { name: "End dormancy" }));
    await user.click(
      within(screen.getByRole("alertdialog")).getByRole("button", { name: "End dormancy" }),
    );
    const start = await history.findByRole("button", { name: "Start dormancy" });
    journal.editDormancy.mockResolvedValueOnce({
      kind: "edited",
      periods: [
        ...periods,
        closed,
        {
          ...ongoing,
          id: Journal.parseDormancyPeriodId("new"),
          startedAt: Journal.parseCalendarDate("2026-01-01"),
        },
      ],
    });
    await user.click(start);
    await user.click(
      within(screen.getByRole("alertdialog")).getByRole("button", { name: "Start dormancy" }),
    );
    await history.findByRole("button", { name: "End dormancy" });
    expect(history.getAllByRole("listitem")).toHaveLength(10);
    expect(history.getAllByLabelText("End", { exact: true }).at(-1)).toHaveValue("2025-03-03");
    journal.editDormancy.mockClear();
    await user.click(history.getByRole("button", { name: "Save" }));
    await waitFor(() => {
      expect(launcher).toHaveFocus();
    });
    expect(journal.editDormancy).toHaveBeenCalledExactlyOnceWith("p1", {
      kind: "correctDates",
      periods: [
        { ...periods[10], startedAt: "2025-10-31" },
        { ...periods[2], endedAt: "2025-03-03" },
      ],
    });
  });

  it("should render backend attention in presentation order", async () => {
    const unknownPlant = {
      ...JournalFixtures.buildFicus(),
      id: parsePlantId("unknown"),
      details: {
        ...JournalFixtures.buildFicus().details,
        maybeNickname: parseNickname("Unknown"),
      },
    };
    const unknownUnavailableAttention: AttentionSample = {
      plant: unknownPlant.id,
      watering: {
        kind: "unavailable",
        sampleCount: Journal.parseNonNegativeInt(0),
        maybeElapsed: null,
      },
    };
    const urgentPlant = {
      ...JournalFixtures.buildFicus(),
      id: parsePlantId("urgent"),
      details: {
        ...JournalFixtures.buildFicus().details,
        maybeNickname: parseNickname("Urgent"),
      },
    };
    const urgentRedAlertAttention: AttentionSample = {
      plant: urgentPlant.id,
      watering: {
        kind: "redAlert",
        sampleCount: Journal.parseNonNegativeInt(5),
        averageInterval: parseMilliseconds("0"),
        elapsed: parseMilliseconds("1"),
      },
    };
    const recentlyWateredPlant = {
      ...JournalFixtures.buildFicus(),
      id: parsePlantId("current"),
      details: {
        ...JournalFixtures.buildFicus().details,
        maybeNickname: parseNickname("Current"),
      },
    };
    const recentlyWateredCurrentAttention: AttentionSample = {
      plant: recentlyWateredPlant.id,
      watering: {
        kind: "current",
        sampleCount: Journal.parseNonNegativeInt(5),
        averageInterval: parseMilliseconds("10"),
        elapsed: parseMilliseconds("1"),
      },
    };
    const browsingAttention: Journal.AttentionProjection = {
      measuredAt: parseInstant("2026-01-01T00:00:00Z"),
      plants: [
        recentlyWateredCurrentAttention,
        urgentRedAlertAttention,
        unknownUnavailableAttention,
      ],
    };
    const journal = JournalFixtures.buildJournal({
      attentionProjection: browsingAttention,
      getPlantsResults: [
        { kind: "read", plants: [unknownPlant, urgentPlant, recentlyWateredPlant] },
      ],
      getOperationsByPlantId: Object.fromEntries(
        [unknownPlant, urgentPlant, recentlyWateredPlant].map(({ id }) => [
          id,
          [JournalFixtures.buildOperationsReadResult()],
        ]),
      ),
    });

    renderJournal(journal);

    const articles = await screen.findAllByRole("article");
    expect(articles.map((article) => article.getAttribute("aria-label"))).toEqual([
      "Unknown",
      "Urgent",
      "Current",
    ]);
  });

  it("should reorder cards when a pushed attention projection changes urgency", async () => {
    const ficusId = JournalFixtures.buildFicus().id;
    const monsteraId = JournalFixtures.buildMonstera().id;
    const initialAttention: Journal.AttentionProjection = {
      measuredAt: parseInstant("2026-01-01T00:00:00Z"),
      plants: [
        {
          plant: ficusId,
          watering: {
            kind: "current",
            sampleCount: Journal.parseNonNegativeInt(5),
            averageInterval: parseMilliseconds("86400000"),
            elapsed: parseMilliseconds("43200000"),
          },
        },
        {
          plant: monsteraId,
          watering: {
            kind: "unavailable",
            sampleCount: Journal.parseNonNegativeInt(0),
            maybeElapsed: null,
          },
        },
      ],
    };
    const journal = JournalFixtures.buildJournal({
      attentionProjection: initialAttention,
      getPlantsResults: [
        { kind: "read", plants: [JournalFixtures.buildFicus(), JournalFixtures.buildMonstera()] },
      ],
      getOperationsByPlantId: {
        p1: [JournalFixtures.buildOperationsReadResult()],
        p2: [JournalFixtures.buildOperationsReadResult()],
      },
    });
    renderJournal(journal);
    const initialCards = await screen.findAllByRole("article");
    expect(initialCards.map((c) => c.getAttribute("aria-label"))).toEqual([
      "Monstera deliciosa",
      "Fern",
    ]);

    journal.pushAttention({
      measuredAt: parseInstant("2026-01-02T00:00:00Z"),
      plants: [
        {
          plant: ficusId,
          watering: {
            kind: "redAlert",
            sampleCount: Journal.parseNonNegativeInt(5),
            averageInterval: parseMilliseconds("86400000"),
            elapsed: parseMilliseconds("172800000"),
          },
        },
        {
          plant: monsteraId,
          watering: {
            kind: "current",
            sampleCount: Journal.parseNonNegativeInt(5),
            averageInterval: parseMilliseconds("86400000"),
            elapsed: parseMilliseconds("43200000"),
          },
        },
      ],
    });

    await waitFor(() => {
      expect(screen.getAllByRole("article").map((c) => c.getAttribute("aria-label"))).toEqual([
        "Fern",
        "Monstera deliciosa",
      ]);
    });
  });

  it("should identify a journal containing one active plant", async () => {
    const journal = JournalFixtures.buildJournal({
      getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
      attentionProjection: unavailableFicusAttention,
      getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
    });

    renderJournal(journal);

    const heading = await screen.findByRole("heading", { name: "Plant Journal" });
    const garden = await screen.findByRole("button", { name: /Garden.*1 plant/ });
    const cemetery = screen.getByRole("button", { name: /Cemetery.*0 plants/ });

    expect(heading).toBeInTheDocument();
    expect(screen.queryByText("Care history, growing conditions, and repotting notes.")).toBeNull();
    expect(garden).toHaveAttribute("aria-pressed", "true");
    expect(cemetery).toHaveAttribute("aria-pressed", "false");
  });

  it("should open and close the photos sheet for an active plant", async () => {
    const user = userEvent.setup();
    const journal = JournalFixtures.buildJournal({
      getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
      attentionProjection: unavailableFicusAttention,
      getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
    });

    renderJournal(journal);

    const control = await screen.findByRole("button", { name: "Photos for Fern" });
    await user.click(control);

    const dialog = await screen.findByRole("dialog", { name: "Photos for Fern" });
    expect(dialog).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Close photos for Fern" }));

    await waitFor(() => {
      expect(screen.queryByRole("dialog", { name: "Photos for Fern" })).toBeNull();
    });
    expect(control).toHaveFocus();
  });

  it("should open the photos sheet for an archived plant from the cemetery", async () => {
    const user = userEvent.setup();
    const journal = JournalFixtures.buildJournal({
      getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
      attentionProjection: unavailableFicusAttention,
      getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
    });

    renderJournal(journal);

    await user.click(await screen.findByRole("button", { name: /Cemetery/ }));
    const control = await screen.findByRole("button", { name: "Photos for Fern" });
    await user.click(control);

    expect(await screen.findByRole("dialog", { name: "Photos for Fern" })).toBeInTheDocument();
  });

  it("should select the cemetery from its focusable control", async () => {
    const user = userEvent.setup();
    const journal = JournalFixtures.buildJournal({
      getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
      attentionProjection: unavailableFicusAttention,
      getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
    });
    renderJournal(journal);
    const cemetery = await screen.findByRole("button", { name: /Cemetery.*0 plants/ });

    cemetery.focus();
    await user.click(cemetery);
    const cemeteryView = await screen.findByRole("region", { name: "Cemetery" });
    const garden = screen.getByRole("button", { name: /Garden.*1 plant/ });

    expect(cemeteryView).toBeInTheDocument();
    expect(cemetery).toHaveFocus();
    expect(cemetery).toHaveAttribute("aria-pressed", "true");
    expect(garden).toHaveAttribute("aria-pressed", "false");
  });

  it("should restore the cemetery from its URL after refresh and respond to navigation", async () => {
    const user = userEvent.setup();
    window.history.replaceState(null, "", "/?from=bookmark#journal");
    const journal = JournalFixtures.buildJournal({
      getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
      attentionProjection: unavailableFicusAttention,
      getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
    });
    const mounted = renderJournal(journal);
    await screen.findByRole("region", { name: "Garden" });

    await user.click(screen.getByRole("button", { name: /Cemetery/ }));
    await screen.findByRole("region", { name: "Cemetery" });
    const cemeterySearch = window.location.search;
    const cemeteryHash = window.location.hash;

    mounted.unmount();
    renderJournal(journal);
    const restoredCemetery = await screen.findByRole("region", { name: "Cemetery" });
    const selectedCemetery = screen.getByRole("button", { name: /Cemetery/ });
    const restoredCemeteryLabel = restoredCemetery.getAttribute("aria-label");
    const cemeterySelected = selectedCemetery.getAttribute("aria-pressed");

    window.history.replaceState(null, "", "/?from=bookmark#journal");
    window.dispatchEvent(new PopStateEvent("popstate"));
    const restoredGarden = await screen.findByRole("region", { name: "Garden" });

    expect(cemeterySearch).toBe("?from=bookmark&view=cemetery");
    expect(cemeteryHash).toBe("#journal");
    expect(restoredCemeteryLabel).toBe("Cemetery");
    expect(cemeterySelected).toBe("true");
    expect(restoredGarden).toBeInTheDocument();
    expect(window.location.search).toBe("?from=bookmark");
  });

  it("should report an unavailable cemetery when its bookmarked URL cannot load", async () => {
    window.history.replaceState(null, "", "/?view=cemetery");
    const base = JournalFixtures.buildJournal({
      getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
      attentionProjection: unavailableFicusAttention,
      getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
    });
    const journal = {
      ...base,
      getPlants: (status?: string) =>
        status === "archived" ? Promise.reject(new Error("offline")) : base.getPlants(),
    };

    renderJournal(journal);

    expect(await screen.findByRole("alert")).toHaveTextContent("The journal could not be loaded.");
    const selectedCemetery = screen.getByRole("button", { name: /Cemetery/ });
    expect(selectedCemetery).toHaveAttribute("aria-pressed", "true");
    expect(screen.queryByRole("article", { name: "Fern" })).toBeNull();
  });

  it("should load archived plants only when the cemetery is opened", async () => {
    const user = userEvent.setup();
    const archivedPlant = {
      ...JournalFixtures.buildMonstera(),
      details: { ...JournalFixtures.buildMonstera().details, status: "archived" as const },
    };
    const firstOperation = {
      ...JournalFixtures.buildCareOperation({
        id: "first",
        date: "2026-02-04T10:00:00Z",
        moisture: "dry",
      }),
      plant: archivedPlant.id,
    };
    const latestOperation = {
      ...JournalFixtures.buildCareOperation({
        id: "last",
        date: "2026-04-03T18:00:00Z",
        moisture: "wet",
      }),
      plant: archivedPlant.id,
    };
    const base = JournalFixtures.buildJournalWithCemetery(
      [JournalFixtures.buildFicus()],
      [archivedPlant],
      {
        attentionProjection: unavailableFicusAttention,
        getOperationsByPlantId: {
          p1: [JournalFixtures.buildOperationsReadResult()],
          p2: [
            JournalFixtures.buildOperationsReadResult([latestOperation], true),
            JournalFixtures.buildOperationsReadResult([firstOperation]),
          ],
        },
      },
    );
    const statuses: (string | undefined)[] = [];
    const getOperationDates = vi.fn(() =>
      Promise.resolve({
        kind: "read" as const,
        dates: {
          kind: "recorded" as const,
          first: firstOperation.date,
          last: latestOperation.date,
        },
      }),
    );
    const journal = {
      ...base,
      getPlants: (status?: "active" | "archived") => {
        statuses.push(status);
        return base.getPlants(status);
      },
      getArchivedCount: vi.fn(() =>
        Promise.resolve({ kind: "read" as const, count: Journal.parseNonNegativeInt(2) }),
      ),
      getOperationDates,
    };

    renderJournal(journal);

    const cemetery = await screen.findByRole("button", { name: /Cemetery.*2 plants/ });
    const unopenedStatuses = [...statuses];
    await user.click(cemetery);
    const card = await screen.findByRole("article", { name: "Monstera deliciosa" });
    await user.click(within(card).getByRole("button", { name: "Show operation history" }));
    const history = await within(card).findByRole("table");

    const life = within(card).getByRole("complementary", { name: /Recorded care dates/ });
    const editOperation = within(card).getByRole("button", { name: /Edit recent care operation/ });

    expect(unopenedStatuses).toEqual([undefined]);
    expect(screen.getByRole("button", { name: /Cemetery.*1 plant/ })).toBeInTheDocument();
    expect(within(life).getByText("RIP")).toBeInTheDocument();
    expect(within(life).getByText("04.02.2026")).toBeInTheDocument();
    expect(within(life).getByText("03.04.2026")).toBeInTheDocument();
    expect(within(card).queryByRole("button", { name: /Log operation/ })).toBeNull();
    expect(editOperation).toBeInTheDocument();
    expect(history).toHaveTextContent("04.02.2026");
    expect(getOperationDates).toHaveBeenCalledWith(archivedPlant.id);
    expect(statuses).toEqual([undefined, "archived"]);
  });

  it("should refresh the cemetery list when returning from the garden", async () => {
    const user = userEvent.setup();
    const archivedPlant = {
      ...JournalFixtures.buildMonstera(),
      details: { ...JournalFixtures.buildMonstera().details, status: "archived" as const },
    };
    const base = JournalFixtures.buildJournalWithCemetery(
      [JournalFixtures.buildFicus()],
      [archivedPlant],
      {
        attentionProjection: unavailableFicusAttention,
        getOperationsByPlantId: {
          p1: [JournalFixtures.buildOperationsReadResult()],
          p2: [JournalFixtures.buildOperationsReadResult()],
        },
      },
    );
    const statuses: (string | undefined)[] = [];
    const journal = {
      ...base,
      getArchivedCount: () =>
        Promise.resolve({ kind: "read" as const, count: Journal.parseNonNegativeInt(1) }),
      getPlants: (status?: "active" | "archived") => {
        statuses.push(status);
        return base.getPlants(status);
      },
    };
    renderJournal(journal);
    await screen.findByRole("article", { name: "Fern" });

    await user.click(screen.getByRole("button", { name: /Cemetery.*1 plant/ }));
    await screen.findByRole("article", { name: "Monstera deliciosa" });
    await user.click(screen.getByRole("button", { name: /Garden.*1 plant/ }));
    await user.click(screen.getByRole("button", { name: /Cemetery.*1 plant/ }));
    const cemeteryCard = await screen.findByRole("article", { name: "Monstera deliciosa" });
    const readsBeforeReselect = statuses.length;
    await user.click(screen.getByRole("button", { name: /Cemetery.*1 plant/ }));

    expect(cemeteryCard).toBeInTheDocument();
    expect(statuses).toEqual([undefined, "archived", "archived"]);
    expect(statuses).toHaveLength(readsBeforeReselect);
  });

  it("should fail an archived date read instead of showing a partial cemetery", async () => {
    const user = userEvent.setup();
    const archivedPlant = {
      ...JournalFixtures.buildMonstera(),
      details: { ...JournalFixtures.buildMonstera().details, status: "archived" as const },
    };
    const getOperationDates = vi.fn(() =>
      Promise.resolve({
        kind: "readFailed" as const,
        reason: new Error("private details"),
      }),
    );
    const journal = {
      ...JournalFixtures.buildJournalWithCemetery([JournalFixtures.buildFicus()], [archivedPlant], {
        attentionProjection: unavailableFicusAttention,
        getOperationsByPlantId: {
          p1: [JournalFixtures.buildOperationsReadResult()],
          p2: [JournalFixtures.buildOperationsReadResult()],
        },
      }),
      getArchivedCount: () =>
        Promise.resolve({ kind: "read" as const, count: Journal.parseNonNegativeInt(1) }),
      getOperationDates,
    };
    renderJournal(journal);
    const cemetery = await screen.findByRole("button", { name: /Cemetery.*1 plant/ });

    await user.click(cemetery);
    const alert = await screen.findByRole("alert");
    const incompleteCard = screen.queryByRole("article", { name: "Monstera deliciosa" });
    await user.click(screen.getByRole("button", { name: /Garden.*1 plant/ }));
    const gardenCard = await screen.findByRole("article", { name: "Fern" });

    expect(alert).toHaveTextContent("The journal could not be loaded.");
    expect(incompleteCard).toBeNull();
    expect(getOperationDates).toHaveBeenCalledWith(archivedPlant.id);
    expect(screen.queryByText("private details")).toBeNull();
    expect(gardenCard).toBeInTheDocument();
  });

  it("should report an unreadable cemetery list rather than showing partial cards", async () => {
    const user = userEvent.setup();
    const base = JournalFixtures.buildJournal({
      getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
      attentionProjection: unavailableFicusAttention,
      getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
    });
    const journal = {
      ...base,
      getPlants: (status?: string) =>
        status === "archived"
          ? Promise.resolve({ kind: "readFailed" as const, reason: new Error("offline") })
          : base.getPlants(),
    };
    renderJournal(journal);
    const cemetery = await screen.findByRole("button", { name: /Cemetery.*0 plants/ });

    await user.click(cemetery);
    const alert = await screen.findByRole("alert");

    expect(alert).toHaveTextContent("The journal could not be loaded.");
    expect(screen.queryByRole("article", { name: "Fern" })).toBeNull();
  });

  it("should leave a restored garden visible after an obsolete cemetery read rejects", async () => {
    const user = userEvent.setup();
    let rejectArchived: (reason: Error) => void = () => undefined;
    const archivedRequest = new Promise<GetPlantsResult>((_resolve, reject) => {
      rejectArchived = reject;
    });
    const base = JournalFixtures.buildJournal({
      getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
      attentionProjection: unavailableFicusAttention,
      getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
    });
    const journal = {
      ...base,
      getPlants: (status?: string) => (status === "archived" ? archivedRequest : base.getPlants()),
    };
    renderJournal(journal);
    await screen.findByRole("article", { name: "Fern" });

    await user.click(screen.getByRole("button", { name: /Cemetery.*0 plants/ }));
    await user.click(screen.getByRole("button", { name: /Garden.*1 plant/ }));
    rejectArchived(new Error("stale request"));
    await archivedRequest.catch(() => undefined);
    await Promise.resolve();

    expect(screen.getByRole("article", { name: "Fern" })).toBeInTheDocument();
    expect(screen.queryByRole("alert")).toBeNull();
    await user.click(screen.getByRole("button", { name: /Cemetery.*0 plants/ }));
    expect(await screen.findByRole("alert")).toHaveTextContent("The journal could not be loaded.");
  });

  it("should ignore obsolete cemetery list and history responses after returning to the garden", async () => {
    const user = userEvent.setup();
    const archivedPlant = {
      ...JournalFixtures.buildMonstera(),
      details: { ...JournalFixtures.buildMonstera().details, status: "archived" as const },
    };
    let finishList: (result: GetPlantsResult) => void = () => undefined;
    const pendingList = new Promise<GetPlantsResult>((resolve) => {
      finishList = resolve;
    });
    let finishHistory: (result: GetOperationsResult) => void = () => undefined;
    const pendingHistory = new Promise<GetOperationsResult>((resolve) => {
      finishHistory = resolve;
    });
    const base = JournalFixtures.buildJournal({
      getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
      attentionProjection: unavailableFicusAttention,
      getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
    });
    const getOperationDates = vi.fn(() =>
      Promise.resolve({ kind: "read" as const, dates: { kind: "empty" as const } }),
    );
    let cemeteryReads = 0;
    const journal = {
      ...base,
      getPlants: (status?: string) =>
        status !== "archived"
          ? base.getPlants()
          : cemeteryReads++ === 0
            ? pendingList
            : Promise.resolve({ kind: "read" as const, plants: [archivedPlant] }),
      getOperationDates,
      getOperations: (id: PlantId, window: OperationWindow) =>
        id === archivedPlant.id ? pendingHistory : base.getOperations(id, window),
    };
    renderJournal(journal);
    await screen.findByRole("article", { name: "Fern" });

    await user.click(screen.getByRole("button", { name: /Cemetery.*0 plants/ }));
    await user.click(screen.getByRole("button", { name: /Garden.*1 plant/ }));
    finishList({ kind: "read", plants: [archivedPlant] });
    await pendingList;
    await user.click(screen.getByRole("button", { name: /Cemetery.*0 plants/ }));
    await vi.waitFor(() => {
      expect(getOperationDates).toHaveBeenCalledOnce();
    });
    await user.click(screen.getByRole("button", { name: /Garden.*1 plant/ }));
    finishHistory(JournalFixtures.buildOperationsReadResult());
    await pendingHistory;
    await Promise.resolve();

    expect(screen.getByRole("article", { name: "Fern" })).toBeInTheDocument();
    expect(screen.queryByRole("alert")).toBeNull();
  });

  it("should show a failed archived count read instead of a guessed number", async () => {
    const journal = {
      ...JournalFixtures.buildJournal({
        getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
        attentionProjection: unavailableFicusAttention,
        getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
      }),
      getArchivedCount: () =>
        Promise.resolve({
          kind: "readFailed" as const,
          reason: new Error("private details"),
        }),
    };

    renderJournal(journal);

    expect(await screen.findByRole("alert")).toHaveTextContent("The journal could not be loaded.");
    expect(screen.queryByRole("button", { name: /Cemetery.*0/ })).toBeNull();
  });

  it("should show a pending indicator for an active plant not in the received attention projection", async () => {
    const unprojectedPlant = JournalFixtures.buildMonstera();
    const journal = JournalFixtures.buildJournal({
      attentionProjection: unavailableFicusAttention,
      getPlantsResults: [
        { kind: "read", plants: [JournalFixtures.buildFicus(), unprojectedPlant] },
      ],
      getOperationsByPlantId: {
        p1: [JournalFixtures.buildOperationsReadResult()],
        p2: [JournalFixtures.buildOperationsReadResult()],
      },
    });

    renderJournal(journal);

    const newCard = await screen.findByRole("article", { name: "Monstera deliciosa" });
    expect(
      within(newCard).getByRole("complementary", {
        name: "Attention pending for Monstera deliciosa",
      }),
    ).toBeInTheDocument();
    expect(within(newCard).getByText("No operations yet.")).toBeInTheDocument();
  });

  it("should show the attention feed connection state indicator", async () => {
    const journal = JournalFixtures.buildJournal({
      getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
      attentionProjection: unavailableFicusAttention,
      getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
    });

    renderJournal(journal);

    await screen.findByRole("article", { name: "Fern" });
    const indicator = screen.getByRole("status", { name: "Backend connected" });
    expect(indicator).toBeInTheDocument();
    expect(screen.getByText(/Just updated|Updated \d+s ago/)).toBeInTheDocument();

    journal.setAttentionConnection("disconnected");
    expect(await screen.findByRole("status", { name: "Backend disconnected" })).toBeInTheDocument();
  });

  it("should create a plant from the cemetery without logging care or measuring attention", async () => {
    const user = userEvent.setup();
    const createdPlant = JournalFixtures.buildMonstera();
    const base = JournalFixtures.buildJournal({
      attentionProjection: unavailableFicusAttention,
      getPlantsResults: [
        { kind: "read", plants: [JournalFixtures.buildFicus()] },
        { kind: "read", plants: [JournalFixtures.buildFicus(), createdPlant] },
      ],
      getOperationsByPlantId: {
        p1: [JournalFixtures.buildOperationsReadResult()],
        p2: [JournalFixtures.buildOperationsReadResult()],
      },
    });
    const createPlant = vi
      .fn<(_details: NewPlantDetails) => Promise<Journal.CreatePlantResult>>()
      .mockResolvedValue({ kind: "created", plant: createdPlant });
    const logOperation = vi.fn(
      (id: PlantId, date: Journal.Instant, details: Journal.OperationDetails) =>
        base.logOperation(id, date, details),
    );
    const journal = {
      ...base,
      createPlant,
      logOperation,
      getPlants: (status?: "active" | "archived") =>
        status === "archived"
          ? Promise.resolve({ kind: "read" as const, plants: [] })
          : base.getPlants(),
    };

    renderJournal(journal);
    await screen.findByRole("article", { name: "Fern" });
    await user.click(screen.getByRole("button", { name: /Cemetery.*0 plants/ }));
    await user.click(screen.getByRole("button", { name: "Add plant" }));
    const dialog = screen.getByRole("dialog", { name: "Plant editor" });
    await user.type(
      within(dialog).getByRole("textbox", { name: "Species" }),
      "  Monstera deliciosa  ",
    );
    await user.type(within(dialog).getByRole("textbox", { name: "Location" }), " Kitchen ");
    await user.click(within(dialog).getByRole("button", { name: "Save plant" }));

    const newCard = await screen.findByRole("article", { name: "Monstera deliciosa" });
    expect(
      within(newCard).getByRole("complementary", {
        name: "Attention pending for Monstera deliciosa",
      }),
    ).toBeInTheDocument();
    expect(screen.getByRole("button", { name: /Garden.*2 plants/ })).toHaveFocus();
    expect(createPlant).toHaveBeenCalledOnce();
    expect(createPlant.mock.calls[0]?.[0]).toMatchObject({
      species: "Monstera deliciosa",
      location: "Kitchen",
      substrate: [{ share: 100 }],
    });
    expect(logOperation).not.toHaveBeenCalled();
  });

  it("should keep invalid and failed plant creation editable without duplicating a saved plant", async () => {
    const user = userEvent.setup();
    const createdPlant = JournalFixtures.buildMonstera();
    const base = JournalFixtures.buildJournal({
      attentionProjection: unavailableFicusAttention,
      getPlantsResults: [
        { kind: "read", plants: [JournalFixtures.buildFicus()] },
        { kind: "readFailed", reason: new Error("offline") },
      ],
      getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
    });
    const createPlant = vi
      .fn()
      .mockResolvedValueOnce({ kind: "createFailed", reason: new Error("offline") })
      .mockResolvedValueOnce({ kind: "created", plant: createdPlant });
    const journal = { ...base, createPlant };

    renderJournal(journal);
    await screen.findByRole("article", { name: "Fern" });
    await user.click(screen.getByRole("button", { name: "Add plant" }));
    const dialog = screen.getByRole("dialog", { name: "Plant editor" });
    await user.click(within(dialog).getByRole("button", { name: "Save plant" }));
    expect(within(dialog).getByRole("alert")).toHaveTextContent("Enter a species.");
    expect(createPlant).not.toHaveBeenCalled();
    await user.type(within(dialog).getByRole("textbox", { name: "Species" }), "Monstera deliciosa");
    await user.type(within(dialog).getByRole("textbox", { name: "Location" }), "Kitchen");
    await user.click(within(dialog).getByRole("button", { name: "Save plant" }));
    expect(await within(dialog).findByText("The plant could not be saved.")).toBeInTheDocument();
    expect(within(dialog).getByRole("textbox", { name: "Species" })).toHaveValue(
      "Monstera deliciosa",
    );
    await user.click(within(dialog).getByRole("button", { name: "Save plant" }));

    await vi.waitFor(() => {
      expect(screen.getByRole("alert")).toHaveTextContent(
        "Plant was saved, but the garden could not be loaded.",
      );
    });
    expect(screen.queryByRole("dialog", { name: "Plant editor" })).not.toBeInTheDocument();
    expect(createPlant).toHaveBeenCalledTimes(2);
    expect(screen.getByRole("button", { name: /Garden.*1 plant/ })).toHaveFocus();
  });

  it("should keep the plant sheet open when plant creation is rejected", async () => {
    const user = userEvent.setup();
    const base = JournalFixtures.buildJournal({
      getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
      attentionProjection: unavailableFicusAttention,
      getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
    });
    const journal = {
      ...base,
      createPlant: () => Promise.reject(new Error("private connection")),
    };
    renderJournal(journal);
    await screen.findByRole("article", { name: "Fern" });
    await user.click(screen.getByRole("button", { name: "Add plant" }));
    const dialog = screen.getByRole("dialog", { name: "Plant editor" });
    await user.type(within(dialog).getByRole("textbox", { name: "Species" }), "Aloe");
    await user.type(within(dialog).getByRole("textbox", { name: "Location" }), "Office");
    await user.click(within(dialog).getByRole("button", { name: "Save plant" }));

    expect(await within(dialog).findByRole("alert")).toHaveTextContent(
      "The plant could not be saved.",
    );
    expect(within(dialog).getByRole("textbox", { name: "Species" })).toHaveValue("Aloe");
    expect(dialog).toHaveFocus();
    expect(screen.queryByText("private connection")).not.toBeInTheDocument();
  });

  it.each([
    {
      mode: "create" as const,
      expectedFocus: "Add plant",
    },
    {
      mode: "edit" as const,
      expectedFocus: "Edit Fern",
    },
  ])(
    "should cancel plant $mode without a write and return focus to the trigger",
    async ({ expectedFocus }) => {
      const user = userEvent.setup();
      const base = JournalFixtures.buildJournal({
        getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
        attentionProjection: unavailableFicusAttention,
        getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
      });
      const createPlant = vi.fn((details: NewPlantDetails) => base.createPlant(details));
      const editPlant = vi.fn((id: PlantId, details: NewPlantDetails) =>
        base.editPlant(id, details),
      );
      const journal = { ...base, createPlant, editPlant };
      renderJournal(journal);
      await screen.findByRole("article", { name: "Fern" });
      await user.click(screen.getByRole("button", { name: expectedFocus }));
      await user.click(screen.getByRole("button", { name: "Collapse plant editor" }));

      await vi.waitFor(() => {
        expect(screen.queryByRole("dialog", { name: "Plant editor" })).toBeNull();
      });
      expect(screen.getByRole("button", { name: expectedFocus })).toHaveFocus();
      expect(createPlant).not.toHaveBeenCalled();
      expect(editPlant).not.toHaveBeenCalled();
    },
  );

  it("should show saved substrate mixes in the plant editor and collapse it on Escape", async () => {
    const user = userEvent.setup();
    const existingMix: Journal.SubstrateMix = {
      id: Journal.parseSubstrateMixId("00000000-0000-4000-8000-000000000013"),
      name: Journal.parseSubstrateMixName("Bark mix"),
      maybeNotes: null,
      substrate: Journal.makeSubstrate([
        {
          component: Journal.parseSubstrateComponentId("00000000-0000-4000-8000-000000000004"),
          share: Journal.parsePercentage(100),
        },
      ]),
    };
    const journal = JournalFixtures.buildJournal({
      getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
      attentionProjection: unavailableFicusAttention,
      getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
      getSubstrateMixesResult: { kind: "read", entries: [existingMix] },
    });
    renderJournal(journal);
    await screen.findByRole("article", { name: "Fern" });
    await user.click(screen.getByRole("button", { name: "Add plant" }));
    await user.click(screen.getByRole("button", { name: "Load saved mix" }));
    expect(screen.getByRole("dialog", { name: "Load substrate mix" })).toBeInTheDocument();
    expect(screen.getByText("Bark mix")).toBeInTheDocument();

    await user.keyboard("{Escape}");
    await vi.waitFor(() => {
      expect(screen.queryByRole("dialog", { name: "Load substrate mix" })).toBeNull();
    });
    await user.keyboard("{Escape}");
    await vi.waitFor(() => {
      expect(screen.queryByRole("dialog", { name: "Plant editor" })).toBeNull();
    });
  });

  it("should edit an active plant's details without logging an operation and refocus the edit control", async () => {
    const user = userEvent.setup();
    const base = JournalFixtures.buildJournal({
      getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
      attentionProjection: unavailableFicusAttention,
      getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
    });
    const editPlant = vi
      .fn<(_id: PlantId, _details: NewPlantDetails) => Promise<Journal.EditPlantResult>>()
      .mockResolvedValue({ kind: "edited" });
    const journal = { ...base, editPlant };
    renderJournal(journal);
    await screen.findByRole("article", { name: "Fern" });
    await user.click(screen.getByRole("button", { name: "Edit Fern" }));
    const dialog = screen.getByRole("dialog", { name: "Plant editor" });
    expect(within(dialog).getByRole("heading", { name: "Edit plant" })).toBeInTheDocument();
    expect(within(dialog).getByRole("textbox", { name: "Species" })).toHaveValue("Ficus lyrata");
    const location = within(dialog).getByRole("textbox", { name: "Location" });
    await user.clear(location);
    await user.type(location, "Living room");
    await user.click(within(dialog).getByRole("button", { name: "Save" }));

    await vi.waitFor(() => {
      expect(screen.queryByRole("dialog", { name: "Plant editor" })).toBeNull();
    });
    expect(editPlant).toHaveBeenCalledOnce();
    expect(editPlant.mock.calls[0]?.[0]).toEqual(JournalFixtures.buildFicus().id);
    expect(editPlant.mock.calls[0]?.[1]).toMatchObject({ location: "Living room" });
    expect(screen.getByRole("button", { name: "Edit Fern" })).toHaveFocus();
  });

  it("should report an edited plant whose garden reload rejects", async () => {
    const user = userEvent.setup();
    const base = JournalFixtures.buildJournal({
      getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
      attentionProjection: unavailableFicusAttention,
      getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
    });
    let gardenReads = 0;
    const journal = {
      ...base,
      getPlants: (status?: string) =>
        status === "archived"
          ? base.getPlants()
          : gardenReads++ === 0
            ? base.getPlants()
            : Promise.reject(new Error("private details")),
      editPlant: () => Promise.resolve({ kind: "edited" as const }),
    };
    renderJournal(journal);
    await screen.findByRole("article", { name: "Fern" });
    await user.click(screen.getByRole("button", { name: "Edit Fern" }));
    const dialog = screen.getByRole("dialog", { name: "Plant editor" });
    await user.click(within(dialog).getByRole("button", { name: "Save" }));

    await vi.waitFor(() => {
      expect(screen.getByRole("alert")).toHaveTextContent("The journal could not be loaded.");
    });
    expect(screen.queryByText("private details")).not.toBeInTheDocument();
  });

  it.each([
    [{ kind: "plantMissing" as const }, "This plant no longer exists."],
    [{ kind: "plantArchived" as const }, "This plant is archived and can no longer be edited."],
    [{ kind: "unknownComponent" as const }, "Choose known substrate components."],
    [
      { kind: "catalogReadFailed" as const, reason: new Error("private catalog") },
      "The substrate catalog could not be read. Try again.",
    ],
    [
      { kind: "editFailed" as const, reason: new Error("private write") },
      "The plant could not be saved.",
    ],
    [new Error("private connection"), "The plant could not be saved."],
  ])("should keep the plant sheet open when editing reports %o", async (outcome, message) => {
    const user = userEvent.setup();
    const base = JournalFixtures.buildJournal({
      getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
      attentionProjection: unavailableFicusAttention,
      getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
    });
    const journal = {
      ...base,
      editPlant: () =>
        outcome instanceof Error ? Promise.reject(outcome) : Promise.resolve(outcome),
    };
    renderJournal(journal);
    await screen.findByRole("article", { name: "Fern" });
    await user.click(screen.getByRole("button", { name: "Edit Fern" }));
    const dialog = screen.getByRole("dialog", { name: "Plant editor" });

    await user.click(within(dialog).getByRole("button", { name: "Save" }));

    expect(await within(dialog).findByRole("alert")).toHaveTextContent(message);
  });

  it("should fail the journal load when current plants cannot be read or pushed attention is unmatched", async () => {
    const unrelatedSample = {
      plant: JournalFixtures.buildMonstera().id,
      watering: {
        kind: "unavailable" as const,
        sampleCount: Journal.parseNonNegativeInt(0),
        maybeElapsed: null,
      },
    };
    const mismatchedAttention: Journal.AttentionProjection = {
      ...unavailableFicusAttention,
      plants: [...unavailableFicusAttention.plants, unrelatedSample],
    };
    const ficusSample: Journal.AttentionSample = {
      plant: JournalFixtures.buildFicus().id,
      watering: {
        kind: "unavailable",
        sampleCount: Journal.parseNonNegativeInt(0),
        maybeElapsed: null,
      },
    };
    const duplicateAttention: Journal.AttentionProjection = {
      ...unavailableFicusAttention,
      plants: [ficusSample, ficusSample],
    };
    const cases = [
      {
        plants: { kind: "readFailed" as const, reason: new Error("private plant details") },
        attentionProjection: unavailableFicusAttention,
      },
      {
        plants: { kind: "read" as const, plants: [JournalFixtures.buildFicus()] },
        attentionProjection: mismatchedAttention,
      },
      {
        plants: { kind: "read" as const, plants: [JournalFixtures.buildFicus()] },
        attentionProjection: duplicateAttention,
      },
    ];
    for (const { plants, attentionProjection } of cases) {
      const journal = JournalFixtures.buildJournal({
        attentionProjection,
        getPlantsResults: [plants],
      });
      const view = renderJournal(journal);

      const alert = await screen.findByRole("alert");
      expect(alert).toHaveTextContent("The journal could not be loaded.");
      expect(screen.queryByRole("article")).not.toBeInTheDocument();
      view.unmount();
    }
  });

  it("should stop displaying stale attention until the next valid projection", async () => {
    const journal = JournalFixtures.buildJournal({
      getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
      attentionProjection: unavailableFicusAttention,
      getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
    });
    let send: (event: FeedEvent) => void = () => {
      throw new Error("feed not subscribed");
    };
    renderJournal({
      ...journal,
      subscribe(listener) {
        send = listener;
        return journal.subscribe(listener);
      },
    });
    await screen.findByRole("article", { name: "Fern" });

    send({ kind: "malformed" });

    expect(screen.getByLabelText("Attention pending for Fern")).toBeInTheDocument();
    expect(screen.getByText("Awaiting first update")).toBeInTheDocument();

    journal.pushAttention(unavailableFicusAttention);

    expect(screen.queryByLabelText("Attention pending for Fern")).not.toBeInTheDocument();
    expect(screen.queryByText("Awaiting first update")).not.toBeInTheDocument();
  });

  it("should fail when a pushed projection contains a plant outside the active set", async () => {
    const ficusPlant = JournalFixtures.buildFicus();
    const monsteraPlant = JournalFixtures.buildMonstera();
    const ficusOnlyProjection: Journal.AttentionProjection = {
      measuredAt: Journal.parseInstant("2026-01-01T00:00:00Z"),
      plants: [
        {
          plant: ficusPlant.id,
          watering: {
            kind: "unavailable" as const,
            sampleCount: Journal.parseNonNegativeInt(0),
            maybeElapsed: null,
          },
        },
      ],
    };
    const journal = JournalFixtures.buildJournal({
      attentionProjection: ficusOnlyProjection,
      getPlantsResults: [{ kind: "read", plants: [ficusPlant] }],
      getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
    });

    renderJournal(journal);
    await screen.findByRole("article", { name: "Fern" });

    journal.pushAttention({
      measuredAt: Journal.parseInstant("2026-01-02T00:00:00Z"),
      plants: [
        {
          plant: ficusPlant.id,
          watering: {
            kind: "unavailable" as const,
            sampleCount: Journal.parseNonNegativeInt(0),
            maybeElapsed: null,
          },
        },
        {
          plant: monsteraPlant.id,
          watering: {
            kind: "unavailable" as const,
            sampleCount: Journal.parseNonNegativeInt(0),
            maybeElapsed: null,
          },
        },
      ],
    });

    expect(await screen.findByRole("alert")).toHaveTextContent("The journal could not be loaded.");
  });

  it("should remove archived plant ids from the recently-archived set when a projection omits them", async () => {
    const user = userEvent.setup();
    const ficusPlant = JournalFixtures.buildFicus();
    const base = JournalFixtures.buildJournal({
      attentionProjection: unavailableFicusAttention,
      getPlantsResults: [
        { kind: "read", plants: [ficusPlant] },
        { kind: "read", plants: [] },
      ],
      getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
    });
    const journal = {
      ...base,
      getArchivedCount: () =>
        Promise.resolve({ kind: "read" as const, count: Journal.parseNonNegativeInt(1) }),
      archivePlant: () => Promise.resolve({ kind: "archived" as const }),
    };

    renderJournal(journal);
    await screen.findByRole("article", { name: "Fern" });

    await user.click(screen.getByRole("button", { name: "Edit Fern" }));
    await user.click(screen.getByRole("button", { name: "Move to cemetery" }));
    await user.click(
      within(screen.getByRole("alertdialog", { name: "Move Fern to cemetery" })).getByRole(
        "button",
        {
          name: "Move to cemetery",
        },
      ),
    );
    await screen.findByRole("button", { name: /Garden.*0 plants/ });

    journal.pushAttention({ measuredAt: Journal.parseInstant("2026-01-02T00:00:00Z"), plants: [] });

    expect(screen.queryByRole("alert")).toBeNull();
  });

  it.each([
    [
      "operation history readFailed",
      () =>
        JournalFixtures.buildJournal({
          getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
          attentionProjection: unavailableFicusAttention,
          getOperationsByPlantId: {
            p1: [{ kind: "readFailed" as const, reason: new Error("private details") }],
          },
        }),
    ],
    [
      "rejected getPlants",
      () => {
        const base = JournalFixtures.buildJournal();
        return { ...base, getPlants: () => Promise.reject(new Error("private details")) };
      },
    ],
    [
      "substrate catalog failure",
      () =>
        JournalFixtures.buildJournal({
          getSubstrateComponentsResult: {
            kind: "readFailed" as const,
            reason: new Error("private details"),
          },
        }),
    ],
    [
      "pesticide catalog failure",
      () =>
        JournalFixtures.buildJournal({
          getPesticidesResult: {
            kind: "readFailed" as const,
            reason: new Error("private details"),
          },
        }),
    ],
  ])(
    "should fail the journal load on %s without showing the error reason",
    async (_label, makeJournal) => {
      renderJournal(makeJournal());
      expect(await screen.findByRole("alert")).toHaveTextContent(
        "The journal could not be loaded.",
      );
      expect(screen.queryByText("private details")).not.toBeInTheDocument();
    },
  );

  it("should report a saved plant whose garden reload rejects", async () => {
    const user = userEvent.setup();
    const createdPlant = JournalFixtures.buildMonstera();
    const base = JournalFixtures.buildJournal({
      attentionProjection: unavailableFicusAttention,
      getPlantsResults: [{ kind: "read", plants: [JournalFixtures.buildFicus()] }],
      getOperationsByPlantId: { p1: [JournalFixtures.buildOperationsReadResult()] },
    });
    let gardenReads = 0;
    const journal = {
      ...base,
      getPlants: (status?: string) =>
        status === "archived"
          ? base.getPlants()
          : gardenReads++ === 0
            ? base.getPlants()
            : Promise.reject(new Error("private details")),
      createPlant: () => Promise.resolve({ kind: "created" as const, plant: createdPlant }),
    };
    renderJournal(journal);
    await screen.findByRole("article", { name: "Fern" });

    await user.click(screen.getByRole("button", { name: "Add plant" }));
    const dialog = screen.getByRole("dialog", { name: "Plant editor" });
    await user.type(within(dialog).getByRole("textbox", { name: "Species" }), "Monstera deliciosa");
    await user.type(within(dialog).getByRole("textbox", { name: "Location" }), "Kitchen");
    await user.click(within(dialog).getByRole("button", { name: "Save plant" }));

    await vi.waitFor(() => {
      expect(screen.getByRole("alert")).toHaveTextContent(
        "Plant was saved, but the garden could not be loaded.",
      );
    });
    expect(screen.queryByText("private details")).not.toBeInTheDocument();
  });
});
