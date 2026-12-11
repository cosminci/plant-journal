import type { components } from "@contract";
import { describe, expect, it } from "vitest";
import { makeHttpPlantClient } from "../../../src/adapters/http/HttpPlantClient";
import * as Journal from "../../../src/domain/Journal";
import { buildJsonResponse, stubHttpResponses } from "./HttpTestSupport";

const perliteId = Journal.parseSubstrateComponentId("00000000-0000-4000-8000-000000000003");
const wirePart = (share: number, componentId: string = perliteId) => ({ componentId, share });
const plant = (id: string, nickname: string | null = null): Journal.Plant => ({
  id: Journal.parsePlantId(id),
  registeredAt: Journal.parseInstant("2026-02-01T00:00:00Z"),
  details: {
    species: Journal.parseSpecies("Ficus lyrata"),
    maybeNickname: nickname === null ? null : Journal.parseNickname(nickname),
    location: Journal.parseLocation("Balcony"),
    substrate: Journal.makeSubstrate([
      { component: perliteId, share: Journal.parsePercentage(100) },
    ]),
    status: "active",
  },
});
const wirePlant = (value: Journal.Plant): components["schemas"]["Plant"] => ({
  id: value.id,
  registeredAt: value.registeredAt,
  details: {
    species: value.details.species,
    nickname: value.details.maybeNickname,
    location: value.details.location,
    substrate: value.details.substrate.map((part) => ({
      componentId: part.component,
      share: part.share,
    })),
    status: value.details.status,
  },
});

describe("HttpPlantClient", () => {
  it("should read dormancy periods and preserve read failures", async () => {
    const id = Journal.parsePlantId("p1");
    const day = Journal.parseCalendarDate("2026-03-01");
    const open = { id: Journal.parseDormancyPeriodId("winter"), startedAt: day, endedAt: null };
    const serverError = Object.assign(new Error("unavailable"), { status: 500 });
    const requests: Request[] = [];
    const networkError = new Error("offline");
    const client = makeHttpPlantClient(
      stubHttpResponses(
        [
          buildJsonResponse({ periods: [open] }),
          buildJsonResponse({ message: "unavailable" }, 500),
          networkError,
        ],
        requests,
      ),
    );

    const results = await Promise.all(Array.from({ length: 3 }, () => client.getDormancy(id)));

    expect(results).toEqual([
      { kind: "read", periods: [open] },
      { kind: "readFailed", reason: serverError },
      { kind: "readFailed", reason: networkError },
    ]);
    expect(requests.map(({ method, url }) => [method, new URL(url).pathname])).toEqual(
      Array.from({ length: 3 }, () => ["GET", "/plants/p1/dormancy"]),
    );
  });

  it("should encode dormancy edits and distinguish patch outcomes", async () => {
    const id = Journal.parsePlantId("p1");
    const day = Journal.parseCalendarDate("2026-03-01");
    const open = { id: Journal.parseDormancyPeriodId("winter"), startedAt: day, endedAt: null };
    const closed = { ...open, endedAt: day };
    const requests: Request[] = [];
    const networkError = new Error("offline");
    const start = { kind: "start" as const };
    const end = { kind: "end" as const };
    const correct = { kind: "correctDates" as const, periods: [closed] };
    const edits = [start, end, correct, correct, correct, correct, correct];
    const client = makeHttpPlantClient(
      stubHttpResponses(
        [
          buildJsonResponse({ periods: [open] }),
          buildJsonResponse({ periods: [closed] }),
          buildJsonResponse({ periods: [closed] }),
          buildJsonResponse({ message: "invalid" }, 422),
          buildJsonResponse({ message: "missing" }, 404),
          buildJsonResponse({ message: "unavailable" }, 500),
          networkError,
        ],
        requests,
      ),
    );

    const results = [];
    for (const edit of edits) results.push(await client.editDormancy(id, edit));

    expect(results).toEqual([
      { kind: "edited", periods: [open] },
      { kind: "edited", periods: [closed] },
      { kind: "edited", periods: [closed] },
      { kind: "invalid" },
      { kind: "plantMissing" },
      { kind: "editFailed", reason: Object.assign(new Error("unavailable"), { status: 500 }) },
      { kind: "editFailed", reason: networkError },
    ]);
    expect(requests.map(({ method, url }) => [method, new URL(url).pathname])).toEqual(
      edits.map(() => ["PATCH", "/plants/p1/dormancy"]),
    );
    expect(await Promise.all(requests.map((request) => request.json()))).toEqual(edits);
  });

  it("should create one active plant with its initial substrate and no operation request", async () => {
    const createdPlant = plant("p3", "Fern");
    const requests: Request[] = [];
    const client = makeHttpPlantClient(
      stubHttpResponses([buildJsonResponse(wirePlant(createdPlant), 201)], requests),
    );
    const details: Journal.NewPlantDetails = {
      species: createdPlant.details.species,
      maybeNickname: createdPlant.details.maybeNickname,
      location: createdPlant.details.location,
      substrate: createdPlant.details.substrate,
    };

    const result = await client.createPlant(details);
    const body: unknown = await requests[0]?.json();

    expect(result).toEqual({ kind: "created", plant: createdPlant });
    expect(requests).toHaveLength(1);
    expect(requests[0]?.method).toBe("POST");
    expect(new URL(requests[0]?.url ?? "").pathname).toBe("/plants");
    expect(body).toEqual({
      species: "Ficus lyrata",
      nickname: "Fern",
      location: "Balcony",
      substrate: [{ componentId: perliteId, share: 100 }],
    });
  });

  it("should distinguish invalid substrate, unreadable catalog, write failure, and transport failure", async () => {
    const client = makeHttpPlantClient(
      stubHttpResponses([
        buildJsonResponse({ message: "unknown substrate component" }, 422),
        buildJsonResponse({ message: "catalog unavailable" }, 503),
        buildJsonResponse({ message: "invalid plant" }, 400),
        buildJsonResponse({ message: "write unavailable" }, 500),
        new Error("offline"),
      ]),
    );
    const details: Journal.NewPlantDetails = {
      species: Journal.parseSpecies("Aloe"),
      maybeNickname: null,
      location: Journal.parseLocation("Office"),
      substrate: Journal.makeSubstrate([
        { component: perliteId, share: Journal.parsePercentage(100) },
      ]),
    };

    const unknownComponentResult = await client.createPlant(details);
    const catalogFailureResult = await client.createPlant(details);
    const invalidPlantResult = await client.createPlant(details);
    const serverErrorResult = await client.createPlant(details);
    const offlineResult = await client.createPlant(details);

    expect(unknownComponentResult).toEqual({ kind: "unknownComponent" });
    expect(catalogFailureResult).toEqual({
      kind: "catalogReadFailed",
      reason: expect.objectContaining({ status: 503, message: "catalog unavailable" }) as unknown,
    });
    expect(invalidPlantResult).toEqual({
      kind: "createFailed",
      reason: expect.objectContaining({ status: 400, message: "invalid plant" }) as unknown,
    });
    expect(serverErrorResult).toEqual({
      kind: "createFailed",
      reason: expect.objectContaining({ status: 500, message: "write unavailable" }) as unknown,
    });
    expect(offlineResult).toEqual({ kind: "createFailed", reason: new Error("offline") });
  });

  it("should read current plants with active default and archived status filtering", async () => {
    const activePlant = plant("p1", "\u00a0");
    const archivedPlant = {
      ...plant("p2"),
      details: { ...plant("p2").details, status: "archived" as const },
    };
    const requests: Request[] = [];
    const client = makeHttpPlantClient(
      stubHttpResponses(
        [
          buildJsonResponse([wirePlant(activePlant)]),
          buildJsonResponse([wirePlant(archivedPlant)]),
        ],
        requests,
      ),
    );

    const activeResult = await client.getPlants();
    const archivedResult = await client.getPlants("archived");
    const requestedStatuses = requests.map((request) => new URL(request.url).search);
    const expectedArchivedResult = { kind: "read", plants: [archivedPlant] };

    expect(activeResult).toEqual({ kind: "read", plants: [activePlant] });
    expect(archivedResult).toEqual(expectedArchivedResult);
    expect(requestedStatuses).toEqual(["", "?status=archived"]);
  });

  it("should report failed plant reads instead of returning stale details", async () => {
    const reason = new Error("offline");
    const httpClient = makeHttpPlantClient(
      stubHttpResponses([buildJsonResponse({ message: "plants unavailable" }, 503)]),
    );
    const networkClient = makeHttpPlantClient(stubHttpResponses([reason]));

    await expect(httpClient.getPlants()).resolves.toEqual({
      kind: "readFailed",
      reason: expect.objectContaining({ status: 503, message: "plants unavailable" }) as unknown,
    });
    await expect(networkClient.getPlants()).resolves.toEqual({ kind: "readFailed", reason });
  });

  it.each([
    ["blank species", { species: " " }, "invalid text"],
    ["invalid component ID", { substrate: [wirePart(100, "not-a-uuid")] }, "invalid UUID"],
    ...[0, 1.5, 101].map(
      (share) =>
        [`share ${String(share)}`, { substrate: [wirePart(share)] }, "invalid percentage"] as const,
    ),
    ["empty substrate", { substrate: [] }, "empty substrate"],
    [
      "repeated component",
      { substrate: [wirePart(20), wirePart(30)] },
      "duplicate substrate component",
    ],
    [
      "excess total",
      { substrate: [wirePart(90), wirePart(20, "00000000-0000-4000-8000-000000000004")] },
      "substrate total exceeds 100",
    ],
  ] as const)("should reject a plant response with %s", async (_scenario, details, message) => {
    const valid = wirePlant(plant("p1"));
    const client = makeHttpPlantClient(
      stubHttpResponses([
        buildJsonResponse([{ ...valid, details: { ...valid.details, ...details } }]),
      ]),
    );

    const result = await client.getPlants();

    expect(result).toEqual({ kind: "readFailed", reason: new RangeError(message) });
  });

  it.each([
    ["2026-03-01T00:00:00+99:00", "invalid instant"],
    ["March 1, 2026", "invalid instant"],
  ])("should reject a malformed registration instant %s", async (registeredAt, message) => {
    const client = makeHttpPlantClient(
      stubHttpResponses([buildJsonResponse([{ ...wirePlant(plant("p1")), registeredAt }])]),
    );

    const result = await client.getPlants();

    expect(result).toEqual({ kind: "readFailed", reason: new RangeError(message) });
  });

  it("should reject a dormancy period without a calendar date", async () => {
    const client = makeHttpPlantClient(
      stubHttpResponses([
        buildJsonResponse({ periods: [{ id: "winter", startedAt: "March", endedAt: null }] }),
      ]),
    );

    const result = await client.getDormancy(Journal.parsePlantId("p1"));

    expect(result).toEqual({ kind: "readFailed", reason: new RangeError("invalid calendar date") });
  });

  it.each([
    [new Response("unavailable", { status: 503 }), "unavailable"],
    [new Response(null, { status: 503 }), "HTTP 503"],
    [buildJsonResponse({ message: "" }, 503), "HTTP 503"],
  ])(
    "should keep HTTP status when an API error message is unavailable",
    async (response, message) => {
      const client = makeHttpPlantClient(stubHttpResponses([response]));

      const result = await client.getPlants();

      expect(result).toEqual({
        kind: "readFailed",
        reason: expect.objectContaining({ status: 503, message }) as unknown,
      });
    },
  );

  it("should preserve a transport rejection that is not an Error", async () => {
    const client = makeHttpPlantClient((request) =>
      fetch(request, { signal: AbortSignal.abort("offline") }),
    );

    const result = await client.getPlants();

    expect(result).toEqual({
      kind: "readFailed",
      reason: new Error("plant request failed", { cause: "offline" }),
    });
  });

  it("should read the archived count without fetching the archived plant list", async () => {
    const requests: Request[] = [];
    const client = makeHttpPlantClient(
      stubHttpResponses([buildJsonResponse({ count: 7 })], requests),
    );

    const result = await client.getArchivedCount();
    const paths = requests.map((request) => new URL(request.url).pathname);

    expect(result).toEqual({ kind: "read", count: 7 });
    expect(paths).toEqual(["/plants/archived/count"]);
  });

  it("should report invalid or unavailable archived counts", async () => {
    const client = makeHttpPlantClient(
      stubHttpResponses([
        buildJsonResponse({ count: -1 }),
        buildJsonResponse({ message: "count unavailable" }, 503),
        new Error("offline"),
      ]),
    );

    const malformedCountResult = await client.getArchivedCount();
    const serverErrorResult = await client.getArchivedCount();
    const offlineResult = await client.getArchivedCount();

    expect(malformedCountResult).toEqual({
      kind: "readFailed",
      reason: new RangeError("invalid non-negative integer"),
    });
    expect(serverErrorResult).toEqual({
      kind: "readFailed",
      reason: Object.assign(new Error("count unavailable"), { status: 503 }),
    });
    expect(offlineResult).toEqual({ kind: "readFailed", reason: new Error("offline") });
  });

  it("should translate irreversible archive outcomes", async () => {
    const requests: Request[] = [];
    const client = makeHttpPlantClient(
      stubHttpResponses(
        [
          new Response(null, { status: 204 }),
          buildJsonResponse({ message: "missing" }, 404),
          buildJsonResponse({ message: "already archived" }, 409),
          buildJsonResponse({ message: "archive unavailable" }, 500),
        ],
        requests,
      ),
    );
    const plantId = Journal.parsePlantId("p1");
    const offlineClient = makeHttpPlantClient(stubHttpResponses([new Error("offline")]));

    const archiveResult = await client.archivePlant(plantId);
    const notFoundResult = await client.archivePlant(plantId);
    const conflictResult = await client.archivePlant(plantId);
    const serverErrorResult = await client.archivePlant(plantId);
    const offlineResult = await offlineClient.archivePlant(plantId);

    expect(archiveResult).toEqual({ kind: "archived" });
    expect(notFoundResult).toEqual({ kind: "plantMissing" });
    expect(conflictResult).toEqual({ kind: "alreadyArchived" });
    expect(serverErrorResult).toMatchObject({ kind: "archiveFailed" });
    const requestsMade = await Promise.all(
      requests.map(async (request) => {
        const body: unknown = await request.json();
        return {
          method: request.method,
          path: new URL(request.url).pathname,
          contentType: request.headers.get("content-type"),
          body,
        };
      }),
    );
    expect(requestsMade).toEqual(
      Array(4).fill({
        method: "PATCH",
        path: "/plants/p1",
        contentType: "application/json-patch+json",
        body: [{ op: "replace", path: "/details/status", value: "archived" }],
      }),
    );
    expect(offlineResult).toMatchObject({ kind: "archiveFailed" });
  });

  it("should patch a plant's details directly without logging an operation", async () => {
    const requests: Request[] = [];
    const client = makeHttpPlantClient(
      stubHttpResponses([new Response(null, { status: 204 })], requests),
    );
    const plantId = Journal.parsePlantId("p1");
    const details: Journal.NewPlantDetails = {
      species: Journal.parseSpecies("Monstera deliciosa"),
      maybeNickname: Journal.parseNickname("Monty"),
      location: Journal.parseLocation("Living room"),
      substrate: Journal.makeSubstrate([
        { component: perliteId, share: Journal.parsePercentage(100) },
      ]),
    };

    const result = await client.editPlant(plantId, details);
    const body: unknown = await requests[0]?.json();

    expect(result).toEqual({ kind: "edited" });
    expect(requests[0]?.method).toBe("PATCH");
    expect(new URL(requests[0]?.url ?? "").pathname).toBe("/plants/p1");
    expect(requests[0]?.headers.get("content-type")).toBe("application/json-patch+json");
    expect(body).toEqual([
      {
        op: "replace",
        path: "/details",
        value: {
          species: "Monstera deliciosa",
          nickname: "Monty",
          location: "Living room",
          substrate: [{ componentId: perliteId, share: 100 }],
        },
      },
    ]);
  });

  it("should distinguish missing, not-active, and validation failures when editing", async () => {
    const client = makeHttpPlantClient(
      stubHttpResponses([
        buildJsonResponse({ message: "missing" }, 404),
        buildJsonResponse({ message: "already archived" }, 409),
        buildJsonResponse({ message: "unknown substrate component" }, 422),
        buildJsonResponse({ message: "catalog unavailable" }, 503),
        buildJsonResponse({ message: "edit unavailable" }, 500),
      ]),
    );
    const offlineClient = makeHttpPlantClient(stubHttpResponses([new Error("offline")]));
    const plantId = Journal.parsePlantId("p1");
    const details: Journal.NewPlantDetails = {
      species: Journal.parseSpecies("Aloe"),
      maybeNickname: null,
      location: Journal.parseLocation("Office"),
      substrate: Journal.makeSubstrate([
        { component: perliteId, share: Journal.parsePercentage(100) },
      ]),
    };

    const notFoundResult = await client.editPlant(plantId, details);
    const conflictResult = await client.editPlant(plantId, details);
    const unknownComponentResult = await client.editPlant(plantId, details);
    const catalogFailureResult = await client.editPlant(plantId, details);
    const serverErrorResult = await client.editPlant(plantId, details);
    const offlineResult = await offlineClient.editPlant(plantId, details);

    expect(notFoundResult).toEqual({ kind: "plantMissing" });
    expect(conflictResult).toEqual({ kind: "plantArchived" });
    expect(unknownComponentResult).toEqual({ kind: "unknownComponent" });
    expect(catalogFailureResult).toEqual({
      kind: "catalogReadFailed",
      reason: Object.assign(new Error("catalog unavailable"), { status: 503 }),
    });
    expect(serverErrorResult).toEqual({
      kind: "editFailed",
      reason: Object.assign(new Error("edit unavailable"), { status: 500 }),
    });
    expect(offlineResult).toEqual({ kind: "editFailed", reason: new Error("offline") });
  });
});
