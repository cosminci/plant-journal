import * as Journal from "../../src/domain/Journal";
import { render, screen, within } from "@solidjs/testing-library";
import userEvent from "@testing-library/user-event";
import { afterEach, describe, expect, it, vi } from "vitest";
import { PlantCard } from "../../src/app/PlantCard";
import {
  parseInstant,
  parseMilliseconds,
  parseSubstrateComponentName,
  parsePesticideId,
  parseSubstrateComponentId,
} from "../../src/domain/Journal";

const ficusPlant: Journal.Plant = {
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
const attentionMeasuredAt = parseInstant("2026-01-01T00:00:00Z");
const currentWatering = {
  kind: "current" as const,
  sampleCount: Journal.parseNonNegativeInt(5),
  averageInterval: parseMilliseconds("187200000"),
  elapsed: parseMilliseconds("144000000"),
};
const unknownWatering = {
  kind: "unavailable" as const,
  sampleCount: Journal.parseNonNegativeInt(4),
  maybeElapsed: null,
};
const redAlertWatering = {
  kind: "redAlert" as const,
  sampleCount: Journal.parseNonNegativeInt(5),
  averageInterval: parseMilliseconds("3600000"),
  elapsed: parseMilliseconds("176400000"),
};
const overdueWatering = {
  kind: "overdue" as const,
  sampleCount: Journal.parseNonNegativeInt(5),
  averageInterval: parseMilliseconds("86400000"),
  elapsed: parseMilliseconds("90000000"),
};
const emptyCardProps = {
  plant: ficusPlant,
  measuredAt: attentionMeasuredAt,
  operationPage: { operations: [], hasNextPage: false },
  substrateComponents: [],
  pesticides: [],
  getOperations: () =>
    Promise.resolve({ kind: "read", page: { operations: [], hasNextPage: false } } as const),
  onLog: () => undefined,
  onEditPlant: () => undefined,
  onViewPhotos: () => undefined,
  onEdit: () => undefined,
  operationChange: undefined,
};
const archivedFicus = {
  ...ficusPlant,
  details: { ...ficusPlant.details, status: "archived" as const },
};
const archivedCardProps = {
  kind: "cemetery" as const,
  plant: archivedFicus,
  dates: { kind: "empty" as const },
  operationPage: emptyCardProps.operationPage,
  substrateComponents: emptyCardProps.substrateComponents,
  pesticides: emptyCardProps.pesticides,
  getOperations: emptyCardProps.getOperations,
  onViewPhotos: () => undefined,
  onEdit: emptyCardProps.onEdit,
  operationChange: emptyCardProps.operationChange,
};

describe("plant cards", () => {
  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  it("should show a pending attention indicator when no projection has arrived", () => {
    render(() => <PlantCard {...emptyCardProps} />);

    const pendingIndicator = screen.getByRole("complementary", {
      name: "Attention pending for Fern",
    });
    expect(pendingIndicator).toBeInTheDocument();
    expect(screen.queryByRole("img", { name: /dorman/i })).not.toBeInTheDocument();
    expect(
      screen.queryByRole("button", { name: "Watering attention details for Fern" }),
    ).toBeNull();
  });

  it("should distinguish edit controls for same-day care operations", async () => {
    const user = userEvent.setup();
    const componentId = parseSubstrateComponentId("00000000-0000-4000-8000-000000000003");
    const onEdit = vi.fn();
    render(() => (
      <PlantCard
        plant={ficusPlant}
        watering={currentWatering}
        measuredAt={attentionMeasuredAt}
        operationPage={{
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
          hasNextPage: false,
        }}
        substrateComponents={[
          {
            id: componentId,
            data: { name: parseSubstrateComponentName("Perlite"), maybeInfo: null },
            status: "active",
          },
        ]}
        pesticides={[]}
        getOperations={() =>
          Promise.resolve({ kind: "read", page: { operations: [], hasNextPage: false } })
        }
        operationChange={undefined}
        onLog={() => undefined}
        onEditPlant={() => undefined}
        onViewPhotos={() => undefined}
        onEdit={onEdit}
      />
    ));

    const firstEdit = screen.getByRole("button", {
      name: "Edit recent care operation 1 from 3rd of March",
    });
    expect(firstEdit).toBeInTheDocument();
    expect(
      screen.getByRole("button", { name: "Edit recent care operation 2 from 3rd of March" }),
    ).toBeInTheDocument();
    await user.click(firstEdit);
    expect(onEdit).toHaveBeenCalledOnce();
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
    render(() => (
      <PlantCard
        {...emptyCardProps}
        watering={currentWatering}
        operationPage={{
          operations: days.map((day): Journal.Operation => ({
            id: Journal.parseOperationId(`o${String(day)}`),
            plant: Journal.parsePlantId("p1"),
            date: Journal.parseInstant(`2026-03-${String(day).padStart(2, "0")}T08:00:00Z`),
            details: {
              kind: "care",
              actions: new Set(["watered"]),
              pesticides: new Set(),
              moisture: "wet",
              maybeNote: null,
            },
          })),
          hasNextPage: false,
        }}
      />
    ));

    const orderedDates = () =>
      screen.getAllByRole("time").map((time) => within(time).getByText(/of March/).textContent);

    // Desktop row reads left-to-right, so oldest-first.
    expect(orderedDates()).toEqual(["11th of March", "13th of March", "23rd of March"]);

    // Crossing to the stacked cards view flips to newest-first, top-down.
    cardLayoutMatches = true;
    listeners.forEach((listener) => {
      listener({ matches: true } as MediaQueryListEvent);
    });
    expect(orderedDates()).toEqual(["23rd of March", "13th of March", "11th of March"]);
  });

  it("should show history access only when older operations exist", () => {
    const props = {
      plant: ficusPlant,
      watering: currentWatering,
      measuredAt: attentionMeasuredAt,
      substrateComponents: [],
      pesticides: [],
      getOperations: () =>
        Promise.resolve({ kind: "read", page: { operations: [], hasNextPage: false } } as const),
      onLog: () => undefined,
      onEditPlant: () => undefined,
      onViewPhotos: () => undefined,
      onEdit: () => undefined,
      operationChange: undefined,
    };
    const { unmount } = render(() => (
      <PlantCard
        {...props}
        operationPage={{
          operations: [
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
          hasNextPage: false,
        }}
      />
    ));
    expect(
      screen.queryByRole("button", { name: "Show operation history" }),
    ).not.toBeInTheDocument();
    unmount();

    render(() => (
      <PlantCard
        {...props}
        operationPage={{
          operations: [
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
          hasNextPage: true,
        }}
      />
    ));
    expect(screen.getByRole("button", { name: "Show operation history" })).toBeInTheDocument();
  });

  it("should show recorded cemetery dates without an add-operation control", () => {
    const dates = {
      kind: "recorded" as const,
      first: parseInstant("2026-02-04T10:00:00Z"),
      last: parseInstant("2026-04-03T18:00:00Z"),
    };

    render(() => <PlantCard {...archivedCardProps} dates={dates} />);

    expect(screen.getByText("RIP")).toBeInTheDocument();
    expect(screen.getByText("04.02.2026")).toBeInTheDocument();
    expect(screen.getByText("03.04.2026")).toBeInTheDocument();
    expect(screen.queryByText("01.02.2026")).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Log operation for Fern" })).toBeNull();
  });

  it("should show an unknown care range for a cemetery plant without operations", () => {
    render(() => <PlantCard {...archivedCardProps} />);

    expect(screen.getByText("Unknown")).toBeInTheDocument();
    expect(screen.queryByText("01.02.2026")).not.toBeInTheDocument();
  });

  it("should show the same recorded start and end date for a single operation", () => {
    const recordedDate = parseInstant("2026-02-01T10:00:00Z");
    const dates = { kind: "recorded" as const, first: recordedDate, last: recordedDate };

    render(() => <PlantCard {...archivedCardProps} dates={dates} />);

    expect(screen.getAllByText("01.02.2026")).toHaveLength(2);
  });

  it("should offer editing from an active plant summary", async () => {
    const user = userEvent.setup();
    const onEditPlant = vi.fn();

    render(() => (
      <PlantCard {...emptyCardProps} watering={currentWatering} onEditPlant={onEditPlant} />
    ));

    expect(screen.queryByRole("button", { name: "Archive Fern" })).toBeNull();

    await user.click(screen.getByRole("button", { name: "Edit Fern" }));
    expect(onEditPlant).toHaveBeenCalledOnce();
    expect(onEditPlant).toHaveBeenCalledWith(ficusPlant);
  });

  it("should not offer editing or archiving a cemetery plant", () => {
    render(() => <PlantCard {...archivedCardProps} />);

    expect(screen.queryByRole("button", { name: "Edit Fern" })).not.toBeInTheDocument();
  });

  it(`should render ${unknownWatering.kind} watering with an unavailable cadence`, async () => {
    const user = userEvent.setup();
    render(() => <PlantCard {...emptyCardProps} watering={unknownWatering} />);

    expect(screen.getByLabelText("Watering cadence unavailable").textContent).toBe("");
    await user.tab();
    expect(
      screen.getByRole("button", { name: "Watering attention details for Fern" }),
    ).toHaveFocus();
    const expectedDetails = "Insufficient watering operations.";
    expect(screen.getByRole("tooltip")).toHaveTextContent(expectedDetails);
  });

  it(`should render ${currentWatering.kind} watering with time until it is due`, async () => {
    vi.useFakeTimers();
    const user = userEvent.setup({ advanceTimers: vi.advanceTimersByTime });
    vi.setSystemTime(new Date("2026-01-01T00:03:00Z"));
    render(() => <PlantCard {...emptyCardProps} watering={currentWatering} />);

    expect(screen.getByLabelText("Watering current").textContent).toBe("");
    expect(screen.getByText("in 12h")).toBeInTheDocument();
    await user.tab();
    expect(
      screen.getByRole("button", { name: "Watering attention details for Fern" }),
    ).toHaveFocus();
    const tooltip = screen.getByRole("tooltip");
    expect(within(tooltip).getByText("Watering operations")).toBeInTheDocument();
    expect(within(tooltip).getByText("5 considered")).toBeInTheDocument();
    expect(within(tooltip).getByText("2 days and 4 hours")).toBeInTheDocument();
    expect(within(tooltip).getByText("3 minutes ago")).toBeInTheDocument();
  });

  it(`should render ${overdueWatering.kind} watering with the overdue duration`, async () => {
    vi.useFakeTimers();
    const user = userEvent.setup({ advanceTimers: vi.advanceTimersByTime });
    vi.setSystemTime(new Date("2026-01-01T00:03:00Z"));
    render(() => <PlantCard {...emptyCardProps} watering={overdueWatering} />);

    expect(screen.getByLabelText("Watering overdue").textContent).toBe("");
    expect(screen.getByText("late 1h")).toBeInTheDocument();
    await user.tab();
    expect(
      screen.getByRole("button", { name: "Watering attention details for Fern" }),
    ).toHaveFocus();
    expect(within(screen.getByRole("tooltip")).getByText("1 day")).toBeInTheDocument();
  });

  it(`should render ${redAlertWatering.kind} watering with the overdue duration`, async () => {
    vi.useFakeTimers();
    const user = userEvent.setup({ advanceTimers: vi.advanceTimersByTime });
    vi.setSystemTime(new Date("2026-01-01T00:01:00Z"));
    render(() => <PlantCard {...emptyCardProps} watering={redAlertWatering} />);

    expect(screen.getByLabelText("Watering red alert").textContent).toBe("");
    expect(screen.getByText("late 2d")).toBeInTheDocument();
    await user.tab();
    expect(
      screen.getByRole("button", { name: "Watering attention details for Fern" }),
    ).toHaveFocus();
    expect(within(screen.getByRole("tooltip")).getByText("1 hour")).toBeInTheDocument();
    expect(within(screen.getByRole("tooltip")).getByText("1 minute ago")).toBeInTheDocument();
  });

  it("should label an unrecognized persisted substrate component", () => {
    render(() => <PlantCard {...emptyCardProps} watering={currentWatering} />);

    expect(screen.getByText("Unknown component 100%")).toBeInTheDocument();
  });

  it("should render an unrecognized persisted pesticide", () => {
    const expectedPesticideId = parsePesticideId("10000000-0000-4000-8001-000000000099");
    render(() => (
      <PlantCard
        {...emptyCardProps}
        watering={currentWatering}
        operationPage={{
          operations: [
            {
              id: Journal.parseOperationId("pesticide"),
              plant: Journal.parsePlantId("p1"),
              date: Journal.parseInstant("2026-03-03T08:00:00Z"),
              details: {
                kind: "care",
                actions: new Set(["pesticide"]),
                pesticides: new Set([expectedPesticideId]),
                moisture: "dry",
                maybeNote: null,
              },
            },
          ],
          hasNextPage: false,
        }}
      />
    ));

    expect(screen.getAllByText("Unknown pesticide").length).toBeGreaterThan(0);
  });
});
