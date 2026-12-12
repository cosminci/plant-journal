import * as Journal from "../../src/domain/Journal";
import { render, screen, within } from "@solidjs/testing-library";
import userEvent from "@testing-library/user-event";
import { afterEach, describe, expect, it, vi } from "vitest";
import { JournalList } from "../../src/app/JournalList";
import type { CemeteryHistory, GardenHistory } from "../../src/usecases/JournalLoader";

describe("journal list", () => {
  afterEach(() => {
    vi.useRealTimers();
  });

  it("should give each garden card its own attention and route its intents to its plant", async () => {
    const user = userEvent.setup();
    const calls: Calls = { intents: [] };
    buildJournalList(calls, {
      histories: [
        {
          kind: "garden",
          plant: fern,
          page: { operations: [], hasNextPage: false },
          periods: [
            {
              id: Journal.parseDormancyPeriodId("d1"),
              startedAt: Journal.parseCalendarDate("2026-01-01"),
              endedAt: Journal.parseCalendarDate("2026-02-01"),
            },
            {
              id: Journal.parseDormancyPeriodId("d2"),
              startedAt: Journal.parseCalendarDate("2026-03-30"),
              endedAt: null,
            },
          ],
        },
        {
          kind: "garden",
          plant: monstera,
          page: { operations: [], hasNextPage: false },
          periods: [],
        },
      ],
      projection: {
        measuredAt: Journal.parseInstant("2026-04-01T00:00:00Z"),
        plants: [
          {
            plant: monstera.id,
            watering: {
              kind: "unavailable",
              sampleCount: Journal.parseNonNegativeInt(0),
              maybeElapsed: null,
            },
          },
        ],
      },
    });

    await user.click(screen.getByRole("button", { name: "Log operation for Monstera" }));
    await user.click(screen.getByRole("button", { name: "Edit Fern" }));
    await user.click(screen.getByRole("button", { name: "Photos for Monstera" }));

    const garden = screen.getByRole("region", { name: "Garden" });
    const fernCard = within(garden).getByRole("article", { name: "Fern" });
    const monsteraCard = within(garden).getByRole("article", { name: "Monstera" });
    expect(within(fernCard).getByRole("complementary", { name: "Dormant" })).toHaveTextContent(
      "2 days",
    );
    expect(
      within(monsteraCard).getByRole("img", { name: "Watering cadence unavailable" }),
    ).toBeInTheDocument();
    expect(screen.queryByRole("status")).toBeNull();
    expect(calls.intents).toEqual(["log p2", "edit plant p1", "photos p2"]);
  });

  it.each([
    {
      view: "garden" as const,
      history: { kind: "garden" as const, periods: [] },
    },
    {
      view: "cemetery" as const,
      history: { kind: "cemetery" as const, dates: { kind: "empty" as const } },
    },
  ])("should read older operations of the expanded $view plant", async ({ view, history }) => {
    const user = userEvent.setup();
    const calls: Calls = { intents: [] };
    const page = { operations: [], hasNextPage: true };
    buildJournalList(calls, {
      view,
      histories: [
        { ...history, plant: fern, page: { operations: [], hasNextPage: false } },
        { ...history, plant: monstera, page },
      ],
    });

    await user.click(screen.getByRole("button", { name: "Show operation history" }));

    expect(
      screen.getByRole("region", { name: view === "garden" ? "Garden" : "Cemetery" }),
    ).toBeInTheDocument();
    expect(calls.intents).toEqual(["operations p2"]);
  });

  it("should announce why the list is empty", () => {
    buildJournalList({ intents: [] }, { emptyMessage: "No plants match your search." });

    expect(screen.getByRole("status")).toHaveTextContent("No plants match your search.");
    expect(screen.queryByRole("article")).toBeNull();
  });
});

const fern: Journal.Plant = {
  id: Journal.parsePlantId("p1"),
  registeredAt: Journal.parseInstant("2026-02-01T00:00:00Z"),
  details: {
    species: Journal.parseSpecies("Ficus lyrata"),
    maybeNickname: Journal.parseNickname("Fern"),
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
const monstera: Journal.Plant = {
  id: Journal.parsePlantId("p2"),
  registeredAt: Journal.parseInstant("2026-02-01T00:00:00Z"),
  details: {
    species: Journal.parseSpecies("Ficus lyrata"),
    maybeNickname: Journal.parseNickname("Monstera"),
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

interface Calls {
  readonly intents: string[];
}

interface Scenario {
  readonly view: "garden" | "cemetery";
  readonly histories: readonly (GardenHistory | CemeteryHistory)[];
  readonly emptyMessage: string;
  readonly projection: Journal.AttentionProjection;
}

const buildJournalList = (calls: Calls, scenario: Partial<Scenario>) => {
  vi.useFakeTimers({ toFake: ["Date"] });
  vi.setSystemTime(new Date("2026-04-01T00:00:00Z"));
  render(() => (
    <JournalList
      view={scenario.view ?? "garden"}
      histories={scenario.histories ?? []}
      emptyMessage={scenario.emptyMessage}
      attentionProjection={scenario.projection}
      substrateComponents={[]}
      pesticides={[]}
      operationChange={undefined}
      getOperations={(plant) => {
        calls.intents.push(`operations ${plant}`);
        return Promise.resolve({ kind: "read", page: { operations: [], hasNextPage: false } });
      }}
      onViewPhotos={(plant) => calls.intents.push(`photos ${plant.id}`)}
      onLog={(plant) => calls.intents.push(`log ${plant}`)}
      onEditPlant={(plant) => calls.intents.push(`edit plant ${plant.id}`)}
      onEdit={() => undefined}
    />
  ));
};
