import * as Journal from "../../domain/Journal";
import type { FeedEvent, PlantAttentionFeed } from "../../domain/PlantAttention";

export const makeWsPlantAttentionFeed = (
  wsFactory: (url: string) => WebSocket,
): PlantAttentionFeed => ({
  subscribe(listener) {
    let stopped = false;
    let socket: WebSocket | undefined;
    let retryTimer: ReturnType<typeof setTimeout> | undefined;

    const reconnect = () => {
      if (stopped) return;
      listener({ kind: "connectionState", state: "disconnected" });
      retryTimer = setTimeout(connect, 5_000);
    };

    const connect = () => {
      const proto = location.protocol === "https:" ? "wss:" : "ws:";
      listener({ kind: "connectionState", state: "connecting" });
      try {
        socket = wsFactory(`${proto}//${location.host}/attention/feed`);
      } catch {
        reconnect();
        return;
      }

      socket.onopen = () => {
        if (stopped) return;
        listener({ kind: "connectionState", state: "connected" });
      };

      socket.onmessage = ({ data }) => {
        if (stopped) return;
        listener(decodeFrame(data));
      };

      socket.onclose = reconnect;
    };

    connect();
    return () => {
      stopped = true;
      clearTimeout(retryTimer);
      socket?.close();
    };
  },
});

const decodeFrame = (data: unknown): FeedEvent => {
  if (typeof data !== "string") return { kind: "malformed" };
  try {
    const { measuredAt, plants } = readObject(JSON.parse(data));
    if (!Array.isArray(plants)) return { kind: "malformed" };
    return {
      kind: "projection",
      projection: {
        measuredAt: Journal.instant(measuredAt),
        plants: plants.map(toAttentionSample),
      },
    };
  } catch {
    return { kind: "malformed" };
  }
};

const readObject = (value: unknown): Record<string, unknown> => {
  if (typeof value !== "object" || value === null) throw new TypeError("expected an object");
  return value as Record<string, unknown>;
};

const toAttentionSample = (value: unknown): Journal.AttentionSample => {
  const { plantId, watering } = readObject(value);
  return { plant: Journal.plantId(plantId), watering: toWateringAttention(watering) };
};

const toWateringAttention = (value: unknown): Journal.WateringAttention => {
  const { kind, sampleCount, elapsedMillis, averageIntervalMillis } = readObject(value);
  const count = Journal.nonNegativeInt(sampleCount);
  switch (kind) {
    case "unavailable":
      return {
        kind,
        sampleCount: count,
        maybeElapsed: elapsedMillis === null ? null : Journal.milliseconds(elapsedMillis),
      };
    case "current":
    case "overdue":
    case "redAlert":
      return {
        kind,
        sampleCount: count,
        averageInterval: Journal.milliseconds(averageIntervalMillis),
        elapsed: Journal.milliseconds(elapsedMillis),
      };
    default:
      throw new TypeError("invalid watering attention");
  }
};
