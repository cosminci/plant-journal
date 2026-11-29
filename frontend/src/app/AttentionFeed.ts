import { createMemo, createSignal, onCleanup, onMount } from "solid-js";
import type * as Journal from "../domain/Journal";
import type { FeedConnectionState, PlantAttentionFeed } from "../domain/PlantAttention";
import { isAttentionProjectionValid } from "../usecases/AttentionProjection";
import { type GardenHistory, findOpenDormancyPeriod } from "../usecases/JournalLoader";
import { orderPlantAttention } from "./PlantAttentionOrdering";

export interface AttentionFeed {
  readonly orderedGardenHistories: () => readonly GardenHistory[];
  readonly attentionProjection: () => Journal.AttentionProjection | undefined;
  readonly connectionState: () => FeedConnectionState;
  readonly lastUpdateAt: () => number | undefined;
  readonly recentlyArchived: ReadonlySet<Journal.PlantId>;
  readonly markRecentlyArchived: (id: Journal.PlantId) => void;
}

export const createAttentionFeed = (
  getFeed: () => PlantAttentionFeed,
  gardenHistories: () => readonly GardenHistory[],
  activeIds: () => ReadonlySet<Journal.PlantId> | undefined,
  onInvalidProjection: () => void,
): AttentionFeed => {
  const [attentionProjection, setAttentionProjection] = createSignal<Journal.AttentionProjection>();
  const [connectionState, setConnectionState] = createSignal<FeedConnectionState>("connecting");
  const [lastUpdateAt, setLastUpdateAt] = createSignal<number>();
  const recentlyArchived = new Set<Journal.PlantId>();

  const orderedGardenHistories = createMemo(() => {
    const samplesById = new Map(attentionProjection()?.plants.map((s) => [s.plant, s]));
    const dormant: GardenHistory[] = [];
    const pending: GardenHistory[] = [];
    const known: (Journal.PlantAttention & { history: GardenHistory })[] = [];
    for (const h of gardenHistories()) {
      if (findOpenDormancyPeriod(h.periods) !== undefined) {
        dormant.push(h);
        continue;
      }
      const sample = samplesById.get(h.plant.id);
      if (sample !== undefined) {
        known.push({ plant: h.plant, watering: sample.watering, history: h });
      } else {
        pending.push(h);
      }
    }
    const sortedKnown = orderPlantAttention(known).map(({ history }) => history);
    return [...pending, ...sortedKnown, ...dormant];
  });

  onMount(() => {
    const unsubscribe = getFeed().subscribe((event) => {
      if (event.kind === "connectionState") {
        setConnectionState(event.state);
      } else if (event.kind === "malformed") {
        setAttentionProjection(undefined);
        setLastUpdateAt(undefined);
      } else {
        const proj = event.projection;
        for (const id of recentlyArchived)
          if (!proj.plants.some((s) => s.plant === id)) recentlyArchived.delete(id);
        const ids = activeIds();
        if (ids !== undefined && !isAttentionProjectionValid(proj, ids, recentlyArchived)) {
          onInvalidProjection();
          return;
        }
        setAttentionProjection(proj);
        setLastUpdateAt(Date.now());
      }
    });
    onCleanup(() => {
      unsubscribe();
    });
  });

  return {
    orderedGardenHistories,
    attentionProjection,
    connectionState,
    lastUpdateAt,
    recentlyArchived,
    markRecentlyArchived: (id) => {
      recentlyArchived.add(id);
    },
  };
};
