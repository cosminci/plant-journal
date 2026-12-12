import * as Journal from "../../src/domain/Journal";
import { render, screen, within } from "@solidjs/testing-library";
import userEvent from "@testing-library/user-event";
import { afterEach, describe, expect, it, vi } from "vitest";
import { PlantCard } from "../../src/app/PlantCard";

describe("plant cards", () => {
  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  it("should summarize a garden plant and report its care intents", async () => {
    const user = userEvent.setup();
    const calls: Calls = { intents: [] };
    buildPlantCard(calls, {
      components: [perlite],
      operations: [
        {
          id: Journal.parseOperationId("o2"),
          plant: Journal.parsePlantId("p1"),
          date: Journal.parseInstant("2026-03-03T12:00:00Z"),
          details: {
            kind: "care",
            actions: new Set(["watered"]),
            pesticides: new Set(),
            moisture: "wet",
            maybeNote: null,
          },
        },
        {
          id: Journal.parseOperationId("o1"),
          plant: Journal.parsePlantId("p1"),
          date: Journal.parseInstant("2026-03-03T08:00:00Z"),
          details: {
            kind: "care",
            actions: new Set(["watered"]),
            pesticides: new Set(),
            moisture: "dry",
            maybeNote: null,
          },
        },
      ],
    });

    await user.click(screen.getByRole("button", { name: "Photos for Fern" }));
    await user.click(screen.getByRole("button", { name: "Edit Fern" }));
    await user.click(screen.getByRole("button", { name: "Log operation for Fern" }));
    await user.click(
      screen.getByRole("button", { name: "Edit recent care operation 1 from 3rd of March" }),
    );

    const card = screen.getByRole("article", { name: "Fern" });
    expect(within(card).getByRole("heading", { name: "Fern" })).toBeInTheDocument();
    expect(within(card).getByText("Balcony")).toBeInTheDocument();
    expect(within(card).getByText("Ficus lyrata")).toBeInTheDocument();
    expect(within(card).getByText("Perlite 100%")).toBeInTheDocument();
    expect(
      screen.getByRole("button", { name: "Edit recent care operation 2 from 3rd of March" }),
    ).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Show operation history" })).toBeNull();
    expect(calls.intents).toEqual(["photos p1", "edit plant p1", "log", "edit o1"]);
  });

  it("should open and edit older operations when the recent page has more", async () => {
    const user = userEvent.setup();
    const calls: Calls = { intents: [] };
    buildPlantCard(calls, {
      components: [perlite],
      hasNextPage: true,
      history: [
        {
          id: Journal.parseOperationId("o9"),
          plant: Journal.parsePlantId("p1"),
          date: Journal.parseInstant("2026-01-05T08:00:00Z"),
          details: {
            kind: "repot",
            substrate: Journal.makeSubstrate([
              { component: perlite.id, share: Journal.parsePercentage(100) },
            ]),
            maybeNote: null,
          },
        },
      ],
    });

    await user.click(screen.getByRole("button", { name: "Show operation history" }));
    const history = await screen.findByRole("table");
    await user.click(
      within(history).getByRole("button", {
        name: "Edit historical repot operation 1 from 05.01.2026",
      }),
    );

    expect(within(history).getByText("Perlite 100%")).toBeInTheDocument();
    expect(calls.intents).toEqual(["edit o9"]);
  });

  it("should order the recent operations to match the active layout", () => {
    // Operations arrive newest-first, as the backend returns them.
    const days = [23, 13, 11];
    const listeners = new Set<(event: MediaQueryListEvent) => void>();
    let cardLayoutMatches = false;
    vi.stubGlobal("matchMedia", (media: string) => ({
      media,
      get matches() {
        return cardLayoutMatches;
      },
      addEventListener: (_type: "change", listener: (event: MediaQueryListEvent) => void) => {
        listeners.add(listener);
      },
      removeEventListener: (_type: "change", listener: (event: MediaQueryListEvent) => void) => {
        listeners.delete(listener);
      },
    }));
    buildPlantCard(
      { intents: [] },
      {
        operations: days.map((day): Journal.Operation => ({
          id: Journal.parseOperationId(`o${String(day)}`),
          plant: Journal.parsePlantId("p1"),
          date: Journal.parseInstant(`2026-03-${String(day)}T08:00:00Z`),
          details: {
            kind: "care",
            actions: new Set(["watered"]),
            pesticides: new Set(),
            moisture: "wet",
            maybeNote: null,
          },
        })),
      },
    );
    const orderedDates = () =>
      screen.getAllByRole("time").map((time) => within(time).getByText(/of March/).textContent);

    const desktopOrder = orderedDates();
    cardLayoutMatches = true;
    listeners.forEach((listener) => {
      listener({ matches: true } as MediaQueryListEvent);
    });
    const cardsOrder = orderedDates();

    // The desktop row reads left-to-right; the stacked cards read top-down.
    expect(desktopOrder).toEqual(["11th of March", "13th of March", "23rd of March"]);
    expect(cardsOrder).toEqual(["23rd of March", "13th of March", "11th of March"]);
  });

  it.each([
    {
      watering: {
        kind: "unavailable" as const,
        sampleCount: Journal.parseNonNegativeInt(4),
        maybeElapsed: null,
      },
      label: "Watering cadence unavailable",
      delta: "",
      details: "Insufficient watering operations.",
    },
    {
      watering: {
        kind: "current" as const,
        sampleCount: Journal.parseNonNegativeInt(5),
        averageInterval: Journal.parseMilliseconds("187200000"),
        elapsed: Journal.parseMilliseconds("144000000"),
      },
      label: "Watering current",
      delta: "in 12h",
      details:
        "Watering operations5 consideredAverage interval2 days and 4 hoursEvaluated3 minutes ago",
    },
    {
      watering: {
        kind: "overdue" as const,
        sampleCount: Journal.parseNonNegativeInt(5),
        averageInterval: Journal.parseMilliseconds("86400000"),
        elapsed: Journal.parseMilliseconds("90000000"),
      },
      label: "Watering overdue",
      delta: "late 1h",
      details: "Watering operations5 consideredAverage interval1 dayEvaluated3 minutes ago",
    },
    {
      watering: {
        kind: "overdue" as const,
        sampleCount: Journal.parseNonNegativeInt(1),
        averageInterval: Journal.parseMilliseconds("90000000"),
        elapsed: Journal.parseMilliseconds("183600000"),
      },
      label: "Watering overdue",
      delta: "late 1d2h",
      details:
        "Watering operations1 consideredAverage interval1 day and 1 hourEvaluated3 minutes ago",
    },
    {
      watering: {
        kind: "redAlert" as const,
        sampleCount: Journal.parseNonNegativeInt(5),
        averageInterval: Journal.parseMilliseconds("3600000"),
        elapsed: Journal.parseMilliseconds("176400000"),
      },
      label: "Watering red alert",
      delta: "late 2d",
      details: "Watering operations5 consideredAverage interval1 hourEvaluated3 minutes ago",
    },
  ])(
    "should show $watering.kind watering as $label, $delta",
    async ({ watering, label, delta, details }) => {
      const user = userEvent.setup();
      buildPlantCard(
        { intents: [] },
        {
          entry: {
            kind: "garden",
            watering,
            measuredAt: Journal.parseInstant("2026-04-01T00:00:00Z"),
          },
          now: "2026-04-01T00:03:00Z",
        },
      );

      await user.tab();

      const status = screen.getByRole("complementary");
      expect(within(status).getByRole("img", { name: label })).toHaveTextContent("");
      expect(status.querySelector(".watering-attention__delta")).toHaveTextContent(delta);
      expect(
        screen.getByRole("button", { name: "Watering attention details for Fern" }),
      ).toHaveFocus();
      expect(screen.getByRole("tooltip")).toHaveTextContent(details);
    },
  );

  it.each([
    { measuredAt: "2026-04-01T00:01:00Z", evaluated: "Evaluated0 minutes ago" },
    { measuredAt: "2026-03-31T23:59:00Z", evaluated: "Evaluated1 minute ago" },
  ])("should report a watering sample measured at $measuredAt as $evaluated", async (row) => {
    const user = userEvent.setup();
    buildPlantCard(
      { intents: [] },
      {
        entry: {
          kind: "garden",
          watering: {
            kind: "redAlert",
            sampleCount: Journal.parseNonNegativeInt(5),
            averageInterval: Journal.parseMilliseconds("3600000"),
            elapsed: Journal.parseMilliseconds("176400000"),
          },
          measuredAt: Journal.parseInstant(row.measuredAt),
        },
        now: "2026-04-01T00:00:00Z",
      },
    );

    await user.tab();

    expect(screen.getByRole("tooltip")).toHaveTextContent(row.evaluated);
  });

  it("should show a dormant plant's days asleep instead of its watering attention", () => {
    buildPlantCard(
      { intents: [] },
      {
        entry: {
          kind: "garden",
          watering: {
            kind: "redAlert",
            sampleCount: Journal.parseNonNegativeInt(5),
            averageInterval: Journal.parseMilliseconds("3600000"),
            elapsed: Journal.parseMilliseconds("176400000"),
          },
          measuredAt: Journal.parseInstant("2026-04-01T00:00:00Z"),
          dormantSince: Journal.parseCalendarDate("2026-03-29"),
        },
        now: "2026-04-01T12:00:00Z",
      },
    );

    const dormant = screen.getByRole("complementary", { name: "Dormant" });
    expect(within(dormant).getByRole("img", { name: "Dormancy icon" })).toBeInTheDocument();
    expect(dormant).toHaveTextContent("3 days");
    expect(screen.queryByRole("img", { name: "Watering red alert" })).toBeNull();
  });

  it("should show attention as pending until a watering sample arrives", () => {
    buildPlantCard({ intents: [] });

    expect(
      screen.getByRole("complementary", { name: "Attention pending for Fern" }),
    ).toBeInTheDocument();
    expect(
      screen.queryByRole("button", { name: "Watering attention details for Fern" }),
    ).toBeNull();
  });

  it.each([
    { dates: { kind: "empty" as const }, recorded: "RIPUnknown" },
    {
      dates: {
        kind: "recorded" as const,
        first: Journal.parseInstant("2026-02-04T10:00:00Z"),
        last: Journal.parseInstant("2026-04-03T18:00:00Z"),
      },
      recorded: "RIP04.02.2026–03.04.2026",
    },
    {
      dates: {
        kind: "recorded" as const,
        first: Journal.parseInstant("2026-02-01T10:00:00Z"),
        last: Journal.parseInstant("2026-02-01T10:00:00Z"),
      },
      recorded: "RIP01.02.2026–01.02.2026",
    },
  ])(
    "should show a cemetery plant's care dates as $recorded, read-only",
    async ({ dates, recorded }) => {
      const user = userEvent.setup();
      const calls: Calls = { intents: [] };
      buildPlantCard(calls, { entry: { kind: "cemetery", dates } });

      await user.click(screen.getByRole("button", { name: "Photos for Fern" }));

      expect(
        screen.getByRole("complementary", { name: "Recorded care dates for Fern" }),
      ).toHaveTextContent(recorded);
      expect(screen.getByText("No operations yet.")).toBeInTheDocument();
      expect(screen.queryByRole("button", { name: "Edit Fern" })).toBeNull();
      expect(screen.queryByRole("button", { name: "Log operation for Fern" })).toBeNull();
      expect(calls.intents).toEqual(["photos p1"]);
    },
  );
});

const perlite: Journal.SubstrateComponent = {
  id: Journal.parseSubstrateComponentId("00000000-0000-4000-8000-000000000003"),
  data: { name: Journal.parseSubstrateComponentName("Perlite"), maybeInfo: null },
  status: "active",
};

interface Calls {
  readonly intents: string[];
}

type Entry =
  | {
      readonly kind: "garden";
      readonly watering?: Journal.WateringAttention;
      readonly measuredAt?: Journal.Instant;
      readonly dormantSince?: Journal.CalendarDate;
    }
  | { readonly kind: "cemetery"; readonly dates: Journal.OperationDates };

interface Scenario {
  readonly entry: Entry;
  readonly operations: readonly Journal.Operation[];
  readonly hasNextPage: boolean;
  readonly history: readonly Journal.Operation[];
  readonly components: readonly Journal.SubstrateComponent[];
  readonly now: string;
}

const buildPlantCard = (calls: Calls, scenario: Partial<Scenario> = {}) => {
  vi.useFakeTimers({ toFake: ["Date"] });
  vi.setSystemTime(new Date(scenario.now ?? "2026-04-01T00:00:00Z"));
  const entry = scenario.entry ?? { kind: "garden" };
  const plant: Journal.Plant = {
    id: Journal.parsePlantId("p1"),
    registeredAt: Journal.parseInstant("2026-02-01T00:00:00Z"),
    details: {
      species: Journal.parseSpecies("Ficus lyrata"),
      maybeNickname: Journal.parseNickname("Fern"),
      location: Journal.parseLocation("Balcony"),
      substrate: Journal.makeSubstrate([
        { component: perlite.id, share: Journal.parsePercentage(100) },
      ]),
      status: entry.kind === "cemetery" ? "archived" : "active",
    },
  };
  const card = {
    plant,
    operationPage: {
      operations: scenario.operations ?? [],
      hasNextPage: scenario.hasNextPage ?? false,
    },
    substrateComponents: scenario.components ?? [],
    pesticides: [],
    getOperations: () =>
      Promise.resolve({
        kind: "read",
        page: { operations: scenario.history ?? [], hasNextPage: false },
      } as const),
    operationChange: undefined,
    onEdit: (operation: Journal.Operation) => calls.intents.push(`edit ${operation.id}`),
    onViewPhotos: (viewed: Journal.Plant) => calls.intents.push(`photos ${viewed.id}`),
  };
  render(() =>
    entry.kind === "cemetery" ? (
      <PlantCard {...card} kind="cemetery" dates={entry.dates} />
    ) : (
      <PlantCard
        {...card}
        watering={entry.watering}
        measuredAt={entry.measuredAt}
        dormantSince={entry.dormantSince}
        onLog={() => calls.intents.push("log")}
        onEditPlant={(edited) => calls.intents.push(`edit plant ${edited.id}`)}
      />
    ),
  );
};
