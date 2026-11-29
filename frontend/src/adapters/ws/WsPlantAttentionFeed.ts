import * as Journal from "../../domain/Journal";
import type { FeedEvent, PlantAttentionFeed } from "../../domain/PlantAttention";

export const makeWsPlantAttentionFeed = (
  wsFactory: (url: string) => WebSocket,
): PlantAttentionFeed => ({
  subscribe(listener) {
    let stopped = false;
    let maybeSocket: WebSocket | undefined;
    let maybeRetryTimer: ReturnType<typeof setTimeout> | undefined;

    const scheduleReconnect = () => {
      if (stopped) return;
      listener({ kind: "connectionState", state: "disconnected" });
      maybeRetryTimer = setTimeout(connect, 5_000);
    };

    const connect = () => {
      const socketProtocol = location.protocol === "https:" ? "wss:" : "ws:";
      listener({ kind: "connectionState", state: "connecting" });
      try {
        maybeSocket = wsFactory(`${socketProtocol}//${location.host}/attention/feed`);
      } catch {
        scheduleReconnect();
        return;
      }

      maybeSocket.onopen = () => {
        if (stopped) return;
        listener({ kind: "connectionState", state: "connected" });
      };

      maybeSocket.onmessage = ({ data: frame }) => {
        if (stopped) return;
        listener(decodeFrame(frame));
      };

      maybeSocket.onclose = scheduleReconnect;
    };

    connect();
    return () => {
      stopped = true;
      clearTimeout(maybeRetryTimer);
      maybeSocket?.close();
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
        measuredAt: Journal.parseInstant(measuredAt),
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
  return { plant: Journal.parsePlantId(plantId), watering: toWateringAttention(watering) };
};

const toWateringAttention = (value: unknown): Journal.WateringAttention => {
  const { kind, sampleCount, elapsedMillis, averageIntervalMillis } = readObject(value);
  const count = Journal.parseNonNegativeInt(sampleCount);
  switch (kind) {
    case "unavailable":
      return {
        kind,
        sampleCount: count,
        maybeElapsed: elapsedMillis === null ? null : Journal.parseMilliseconds(elapsedMillis),
      };
    case "current":
    case "overdue":
    case "redAlert":
      return {
        kind,
        sampleCount: count,
        averageInterval: Journal.parseMilliseconds(averageIntervalMillis),
        elapsed: Journal.parseMilliseconds(elapsedMillis),
      };
    default:
      throw new TypeError("invalid watering attention");
  }
};
