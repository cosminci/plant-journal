import type { components } from "@contract";
import { once } from "node:events";
import { createRequire } from "node:module";
import * as Vitest from "vitest";
import type * as Ws from "ws";
import { makeWsPlantAttentionFeed } from "../../../src/adapters/ws/WsPlantAttentionFeed";
import * as Journal from "../../../src/domain/Journal";
import type { FeedEvent } from "../../../src/domain/PlantAttention";

const { afterEach, beforeEach, describe, expect, it, vi } = Vitest;
const { WebSocketServer, WebSocket: NodeWebSocket } = createRequire(import.meta.url)(
  "ws",
) as typeof Ws;
const makeSocket = (url: string) => ({
  url,
  onopen: null as ((e: Event) => void) | null,
  onmessage: null as ((e: MessageEvent) => void) | null,
  onclose: null as ((e: CloseEvent) => void) | null,
  close: vi.fn<() => void>(),
});

type FakeSocket = ReturnType<typeof makeSocket>;

const makeFakeWsFactory = () => {
  const sockets: FakeSocket[] = [];
  const factory = (url: string) => {
    const socket = makeSocket(url);
    sockets.push(socket);
    return socket as unknown as WebSocket;
  };
  return { factory, sockets };
};

const sampleProjection: Journal.AttentionProjection = {
  measuredAt: Journal.parseInstant("2026-01-10T00:00:00Z"),
  plants: [
    {
      plant: Journal.parsePlantId("p1"),
      watering: {
        kind: "current",
        sampleCount: Journal.parseNonNegativeInt(5),
        averageInterval: Journal.parseMilliseconds("86400000"),
        elapsed: Journal.parseMilliseconds("43200000"),
      },
    },
  ],
};

const wireProjection = JSON.stringify({
  measuredAt: "2026-01-10T00:00:00Z",
  plants: [
    {
      plantId: "p1",
      watering: {
        kind: "current",
        sampleCount: 5,
        averageIntervalMillis: "86400000",
        elapsedMillis: "43200000",
      },
    },
  ],
} satisfies components["schemas"]["AttentionProjection"]);

it("should decode a projection sent by a server over WebSocket", async () => {
  const server = new WebSocketServer({ host: "127.0.0.1", port: 0, path: "/attention/feed" });
  let unsubscribe: (() => void) | undefined;
  const events: FeedEvent[] = [];

  try {
    await once(server, "listening");
    const address = server.address();
    if (address === null || typeof address === "string") throw new Error("missing test port");
    vi.stubGlobal("location", { protocol: "http:", host: `127.0.0.1:${String(address.port)}` });
    server.on("connection", (peer) => {
      peer.send(wireProjection);
    });

    unsubscribe = makeWsPlantAttentionFeed(
      (url) => new NodeWebSocket(url) as unknown as WebSocket,
    ).subscribe((event) => events.push(event));

    await vi.waitFor(() => {
      expect(events).toEqual([
        { kind: "connectionState", state: "connecting" },
        { kind: "connectionState", state: "connected" },
        { kind: "projection", projection: sampleProjection },
      ]);
    });
  } finally {
    unsubscribe?.();
    vi.unstubAllGlobals();
    for (const peer of server.clients) peer.terminate();
    const closed = once(server, "close");
    server.close();
    await closed;
  }
});

describe("WsPlantAttentionFeed", () => {
  beforeEach(() => {
    vi.useFakeTimers();
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  it("should connect to the WebSocket feed URL derived from the current location", () => {
    const { factory, sockets } = makeFakeWsFactory();
    const feed = makeWsPlantAttentionFeed(factory);
    const unsubscribe = feed.subscribe(() => undefined);

    unsubscribe();
    expect(sockets[0]?.url).toBe(`ws://${location.host}/attention/feed`);
  });

  it("should use wss protocol when the page is served over https", () => {
    const host = location.host;
    vi.stubGlobal("location", { protocol: "https:", host });
    const { factory, sockets } = makeFakeWsFactory();
    const feed = makeWsPlantAttentionFeed(factory);
    const unsubscribe = feed.subscribe(() => undefined);
    unsubscribe();

    expect(sockets[0]?.url).toBe(`wss://${host}/attention/feed`);
  });

  it("should emit connecting state before the socket opens", () => {
    const { factory } = makeFakeWsFactory();
    const feed = makeWsPlantAttentionFeed(factory);
    const events: FeedEvent[] = [];

    const unsubscribe = feed.subscribe((event) => events.push(event));

    expect(events).toEqual([{ kind: "connectionState", state: "connecting" }]);
    unsubscribe();
  });

  it("should emit connected state when the socket opens", () => {
    const { factory, sockets } = makeFakeWsFactory();
    const feed = makeWsPlantAttentionFeed(factory);
    const events: FeedEvent[] = [];

    const unsubscribe = feed.subscribe((event) => events.push(event));
    sockets[0]?.onopen?.(new Event("open"));

    expect(events).toEqual([
      { kind: "connectionState", state: "connecting" },
      { kind: "connectionState", state: "connected" },
    ]);
    unsubscribe();
  });

  it("should decode and emit an attention projection on message", () => {
    const { factory, sockets } = makeFakeWsFactory();
    const feed = makeWsPlantAttentionFeed(factory);
    const events: FeedEvent[] = [];

    const unsubscribe = feed.subscribe((event) => events.push(event));
    sockets[0]?.onopen?.(new Event("open"));
    sockets[0]?.onmessage?.(new MessageEvent("message", { data: wireProjection }));

    expect(events).toEqual([
      { kind: "connectionState", state: "connecting" },
      { kind: "connectionState", state: "connected" },
      { kind: "projection", projection: sampleProjection },
    ]);
    unsubscribe();
  });

  it.each([
    ["invalid JSON", "not json"],
    ["non-text frame", new Uint8Array()],
    ["non-object projection", "null"],
    ["missing timestamp", '{"plants":[]}'],
    ["invalid timestamp", '{"measuredAt":"2026-02-30T00:00:00Z","plants":[]}'],
    ["non-array plants", '{"measuredAt":"2026-01-10T00:00:00Z","plants":{}}'],
    ["non-object plant", '{"measuredAt":"2026-01-10T00:00:00Z","plants":[null]}'],
    [
      "missing plant ID",
      '{"measuredAt":"2026-01-10T00:00:00Z","plants":[{"watering":{"kind":"unavailable","sampleCount":0,"elapsedMillis":null}}]}',
    ],
    ["missing watering", '{"measuredAt":"2026-01-10T00:00:00Z","plants":[{"plantId":"p1"}]}'],
    ...[
      { kind: "supersonic", sampleCount: 1 },
      { kind: "unavailable", sampleCount: -1, elapsedMillis: null },
      { kind: "unavailable", sampleCount: "1", elapsedMillis: null },
      { kind: "unavailable", sampleCount: 1, elapsedMillis: "not-a-number" },
      { kind: "unavailable", sampleCount: 1 },
      { kind: "current", sampleCount: 5, averageIntervalMillis: "100" },
    ].map(
      (watering) =>
        [
          JSON.stringify(watering),
          JSON.stringify({
            measuredAt: "2026-01-10T00:00:00Z",
            plants: [{ plantId: "p1", watering }],
          }),
        ] as const,
    ),
  ] as const)(
    "should report a malformed frame with %s and accept the next valid frame",
    (_scenario, data) => {
      const { factory, sockets } = makeFakeWsFactory();
      const feed = makeWsPlantAttentionFeed(factory);
      const events: FeedEvent[] = [];

      const unsubscribe = feed.subscribe((event) => events.push(event));
      sockets[0]?.onmessage?.(new MessageEvent("message", { data }));
      sockets[0]?.onmessage?.(new MessageEvent("message", { data: wireProjection }));

      expect(events).toEqual([
        { kind: "connectionState", state: "connecting" },
        { kind: "malformed" },
        { kind: "projection", projection: sampleProjection },
      ]);
      unsubscribe();
    },
  );

  it("should retry when the socket cannot be constructed", () => {
    const { factory, sockets } = makeFakeWsFactory();
    const feed = makeWsPlantAttentionFeed(
      vi.fn(factory).mockImplementationOnce(() => {
        throw new Error("socket unavailable");
      }),
    );
    const events: FeedEvent[] = [];

    const unsubscribe = feed.subscribe((event) => events.push(event));
    vi.advanceTimersByTime(5_000);

    expect(events).toEqual([
      { kind: "connectionState", state: "connecting" },
      { kind: "connectionState", state: "disconnected" },
      { kind: "connectionState", state: "connecting" },
    ]);
    expect(sockets).toHaveLength(1);
    unsubscribe();
  });

  it("should emit disconnected and schedule reconnect when the socket closes before opening", () => {
    const { factory, sockets } = makeFakeWsFactory();
    const feed = makeWsPlantAttentionFeed(factory);
    const events: FeedEvent[] = [];

    const unsubscribe = feed.subscribe((event) => events.push(event));
    sockets[0]?.onclose?.(new CloseEvent("close"));

    expect(events).toEqual([
      { kind: "connectionState", state: "connecting" },
      { kind: "connectionState", state: "disconnected" },
    ]);
    expect(sockets).toHaveLength(1);

    vi.advanceTimersByTime(5_000);

    expect(sockets).toHaveLength(2);
    expect(sockets[1]?.url).toBe(`ws://${location.host}/attention/feed`);
    expect(events.at(-1)).toEqual({ kind: "connectionState", state: "connecting" });
    unsubscribe();
  });

  it("should not reconnect after unsubscribing", () => {
    const { factory, sockets } = makeFakeWsFactory();
    const feed = makeWsPlantAttentionFeed(factory);

    const unsubscribe = feed.subscribe(() => undefined);
    sockets[0]?.onopen?.(new Event("open"));
    unsubscribe();
    sockets[0]?.onclose?.(new CloseEvent("close"));

    vi.advanceTimersByTime(5_000);

    expect(sockets).toHaveLength(1);
    expect(sockets[0]?.close).toHaveBeenCalledOnce();
  });

  it("should not reconnect when unsubscribed after a disconnect scheduled a reconnect", () => {
    const { factory, sockets } = makeFakeWsFactory();
    const feed = makeWsPlantAttentionFeed(factory);

    const unsubscribe = feed.subscribe(() => undefined);
    sockets[0]?.onopen?.(new Event("open"));
    sockets[0]?.onclose?.(new CloseEvent("close"));
    unsubscribe();

    expect(vi.getTimerCount()).toBe(0);
    vi.advanceTimersByTime(5_000);

    expect(sockets).toHaveLength(1);
  });

  it("should ignore open and message events that fire after unsubscribing", () => {
    const { factory, sockets } = makeFakeWsFactory();
    const feed = makeWsPlantAttentionFeed(factory);
    const events: FeedEvent[] = [];

    const unsubscribe = feed.subscribe((event) => events.push(event));
    sockets[0]?.onopen?.(new Event("open"));

    expect(events).toEqual([
      { kind: "connectionState", state: "connecting" },
      { kind: "connectionState", state: "connected" },
    ]);

    unsubscribe();
    sockets[0]?.onopen?.(new Event("open"));
    sockets[0]?.onmessage?.(new MessageEvent("message", { data: wireProjection }));

    expect(events).toEqual([
      { kind: "connectionState", state: "connecting" },
      { kind: "connectionState", state: "connected" },
    ]);
  });

  it("should decode unavailable watering with null and non-null elapsed", () => {
    const { factory, sockets } = makeFakeWsFactory();
    const feed = makeWsPlantAttentionFeed(factory);
    const events: FeedEvent[] = [];
    const wireMsg = JSON.stringify({
      measuredAt: "2026-01-10T00:00:00Z",
      plants: [
        { plantId: "p1", watering: { kind: "unavailable", sampleCount: 3, elapsedMillis: null } },
        {
          plantId: "p2",
          watering: { kind: "unavailable", sampleCount: 4, elapsedMillis: "86400000" },
        },
      ],
    });

    const unsubscribe = feed.subscribe((event) => events.push(event));
    sockets[0]?.onopen?.(new Event("open"));
    sockets[0]?.onmessage?.(new MessageEvent("message", { data: wireMsg }));

    const expected: Journal.AttentionProjection = {
      measuredAt: Journal.parseInstant("2026-01-10T00:00:00Z"),
      plants: [
        {
          plant: Journal.parsePlantId("p1"),
          watering: {
            kind: "unavailable",
            sampleCount: Journal.parseNonNegativeInt(3),
            maybeElapsed: null,
          },
        },
        {
          plant: Journal.parsePlantId("p2"),
          watering: {
            kind: "unavailable",
            sampleCount: Journal.parseNonNegativeInt(4),
            maybeElapsed: Journal.parseMilliseconds("86400000"),
          },
        },
      ],
    };
    expect(events.at(-1)).toEqual({ kind: "projection", projection: expected });
    unsubscribe();
  });
});
