import { renderHook } from "@solidjs/testing-library";
import { afterEach, describe, expect, it, vi } from "vitest";
import { createAttentionFeed } from "../../src/app/AttentionFeed";
import * as Journal from "../../src/domain/Journal";
import type { FeedEvent } from "../../src/domain/PlantAttention";
import type { GardenHistory } from "../../src/usecases/JournalLoader";

describe("AttentionFeed", () => {
  afterEach(() => vi.useRealTimers());

  it("should order pending plants first, then by watering urgency, then dormant plants", () => {
    vi.useFakeTimers({ toFake: ["Date"] });
    vi.setSystemTime(1_000);
    const projection = projectionOf([
      [fern.plant.id, "3600000"],
      [pothos.plant.id, "82800000"],
      [cactus.plant.id, "86400000"],
    ]);
    const refs: Refs = { rejectedProjections: 0, unsubscribes: 0 };
    const { result: feed } = buildAttentionFeed(refs, [fern, cactus, ivy, pothos], activeIds);

    refs.listener?.({ kind: "projection", projection });

    expect(feed.orderedGardenHistories()).toEqual([ivy, pothos, fern, cactus]);
    expect(feed.attentionProjection()).toEqual(projection);
    expect(feed.lastUpdateAt()).toBe(1_000);
    expect(refs.rejectedProjections).toBe(0);
  });

  it("should report the feed connection state, connecting until the feed says otherwise", () => {
    const refs: Refs = { rejectedProjections: 0, unsubscribes: 0 };
    const { result: feed } = buildAttentionFeed(refs, [fern], activeIds);
    const initial = feed.connectionState();

    refs.listener?.({ kind: "connectionState", state: "disconnected" });

    expect(initial).toBe("connecting");
    expect(feed.connectionState()).toBe("disconnected");
  });

  it("should drop stale attention when the feed sends a malformed projection", () => {
    const projection = projectionOf([[fern.plant.id, "82800000"]]);
    const refs: Refs = { rejectedProjections: 0, unsubscribes: 0 };
    const { result: feed } = buildAttentionFeed(refs, [pothos, fern], activeIds);

    refs.listener?.({ kind: "projection", projection });
    refs.listener?.({ kind: "malformed" });

    expect(feed.attentionProjection()).toBeUndefined();
    expect(feed.lastUpdateAt()).toBeUndefined();
    expect(feed.orderedGardenHistories()).toEqual([pothos, fern]);
  });

  it("should reject a projection with a plant outside the active set and keep the current one", () => {
    const current = projectionOf([[fern.plant.id, "3600000"]]);
    const foreign = projectionOf([[Journal.parsePlantId("stranger"), "3600000"]]);
    const refs: Refs = { rejectedProjections: 0, unsubscribes: 0 };
    const { result: feed } = buildAttentionFeed(refs, [fern], activeIds);

    refs.listener?.({ kind: "projection", projection: current });
    refs.listener?.({ kind: "projection", projection: foreign });

    expect(refs.rejectedProjections).toBe(1);
    expect(feed.attentionProjection()).toEqual(current);
  });

  it("should accept a just-archived plant until a projection omits it", () => {
    const archived = Journal.parsePlantId("archived");
    const catchingUp = projectionOf([[archived, "3600000"]]);
    const caughtUp = projectionOf([]);
    const refs: Refs = { rejectedProjections: 0, unsubscribes: 0 };
    const { result: feed } = buildAttentionFeed(refs, [fern], activeIds);

    feed.markRecentlyArchived(archived);
    refs.listener?.({ kind: "projection", projection: catchingUp });
    refs.listener?.({ kind: "projection", projection: caughtUp });
    refs.listener?.({ kind: "projection", projection: catchingUp });

    expect(refs.rejectedProjections).toBe(1);
    expect(feed.recentlyArchived).toEqual(new Set());
    expect(feed.attentionProjection()).toEqual(caughtUp);
  });

  it("should unsubscribe from the feed when its owner is disposed", () => {
    const refs: Refs = { rejectedProjections: 0, unsubscribes: 0 };
    const { cleanup } = buildAttentionFeed(refs, [], undefined);

    cleanup();

    expect(refs.unsubscribes).toBe(1);
  });
});

const fern = historyOf("fern");
const pothos = historyOf("pothos");
const ivy = historyOf("ivy");
const winter = {
  id: Journal.parseDormancyPeriodId("winter"),
  startedAt: Journal.parseCalendarDate("2026-01-01"),
  endedAt: null,
};
const cactus: GardenHistory = { ...historyOf("cactus"), periods: [winter] };
const activeIds = new Set([fern, pothos, ivy, cactus].map(({ plant }) => plant.id));

interface Refs {
  listener?: (event: FeedEvent) => void;
  rejectedProjections: number;
  unsubscribes: number;
}

function buildAttentionFeed(
  refs: Refs,
  histories: readonly GardenHistory[],
  active: ReadonlySet<Journal.PlantId> | undefined,
) {
  const feed = {
    subscribe: (listener: (event: FeedEvent) => void) => {
      refs.listener = listener;
      return () => (refs.unsubscribes += 1);
    },
  };
  return renderHook(() =>
    createAttentionFeed(
      () => feed,
      () => histories,
      () => active,
      () => (refs.rejectedProjections += 1),
    ),
  );
}

function historyOf(id: string): GardenHistory {
  const component = Journal.parseSubstrateComponentId("00000000-0000-4000-8000-000000000003");
  const share = Journal.parsePercentage(100);
  return {
    kind: "garden",
    plant: {
      id: Journal.parsePlantId(id),
      registeredAt: Journal.parseInstant("2026-02-01T00:00:00Z"),
      details: {
        species: Journal.parseSpecies("Ficus lyrata"),
        maybeNickname: null,
        location: Journal.parseLocation("Balcony"),
        substrate: Journal.makeSubstrate([{ component, share }]),
        status: "active",
      },
    },
    page: { operations: [], hasNextPage: false },
    periods: [],
  };
}

function projectionOf(samples: [Journal.PlantId, string][]): Journal.AttentionProjection {
  return {
    measuredAt: Journal.parseInstant("2026-03-01T00:00:00Z"),
    plants: samples.map(([plant, elapsed]) => ({
      plant,
      watering: {
        kind: "current",
        sampleCount: Journal.parseNonNegativeInt(3),
        averageInterval: Journal.parseMilliseconds("86400000"),
        elapsed: Journal.parseMilliseconds(elapsed),
      },
    })),
  };
}
