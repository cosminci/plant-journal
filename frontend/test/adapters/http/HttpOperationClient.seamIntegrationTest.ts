import { describe, expect, it } from "vitest";
import { makeHttpOperationClient } from "../../../src/adapters/http/HttpOperationClient";
import * as Journal from "../../../src/domain/Journal";
import { buildJsonResponse, stubHttpResponses } from "./HttpTestSupport";

const perliteId = Journal.parseSubstrateComponentId("00000000-0000-4000-8000-000000000003");

describe("HttpOperationClient", () => {
  it("should read the first and last operation dates without paging through history", async () => {
    const requests: Request[] = [];
    const client = makeHttpOperationClient(
      stubHttpResponses(
        [
          buildJsonResponse({
            kind: "recorded",
            first: "2026-02-01T10:00:00Z",
            last: "2026-04-03T18:00:00Z",
          }),
          buildJsonResponse({ kind: "empty" }),
        ],
        requests,
      ),
    );
    const plantId = Journal.parsePlantId("p1");

    const recordedResult = await client.getOperationDates(plantId);
    const emptyResult = await client.getOperationDates(plantId);
    const expectedDates = {
      kind: "recorded",
      first: Journal.parseInstant("2026-02-01T10:00:00Z"),
      last: Journal.parseInstant("2026-04-03T18:00:00Z"),
    };

    expect(recordedResult).toEqual({ kind: "read", dates: expectedDates });
    expect(emptyResult).toEqual({ kind: "read", dates: { kind: "empty" } });
    const urls = requests.map(
      (request) => `${new URL(request.url).pathname}${new URL(request.url).search}`,
    );
    expect(urls).toEqual([
      "/operations/date-range?plantId=p1",
      "/operations/date-range?plantId=p1",
    ]);
  });

  it("should reject incomplete or unavailable recorded operation dates", async () => {
    const client = makeHttpOperationClient(
      stubHttpResponses([
        buildJsonResponse({ kind: "recorded", first: "2026-02-01T10:00:00Z", last: null }),
        buildJsonResponse({ message: "missing plant" }, 404),
        new Error("offline"),
      ]),
    );
    const plantId = Journal.parsePlantId("p1");

    const incompleteDatesResult = await client.getOperationDates(plantId);
    const notFoundResult = await client.getOperationDates(plantId);
    const offlineResult = await client.getOperationDates(plantId);

    expect(incompleteDatesResult).toEqual({
      kind: "readFailed",
      reason: new Error("invalid operation date range"),
    });
    expect(notFoundResult).toEqual({
      kind: "readFailed",
      reason: Object.assign(new Error("missing plant"), { status: 404 }),
    });
    expect(offlineResult).toEqual({ kind: "readFailed", reason: new Error("offline") });
  });

  it("should translate plant and operation responses into domain values", async () => {
    const pesticide = Journal.parsePesticideId("00000000-0000-4000-8001-000000000003");
    const requests: Request[] = [];
    const fetch = stubHttpResponses(
      [
        buildJsonResponse({
          operations: [
            {
              id: "o1",
              plantId: "p1",
              date: "2026-01-01T00:00:00Z",
              details: {
                kind: "care",
                actions: ["watered", "pruned"],
                pesticides: [pesticide],
                moisture: "wet",
                notes: "Recovered",
              },
            },
            {
              id: "o2",
              plantId: "p1",
              date: "2026-01-02T00:00:00Z",
              details: {
                kind: "care",
                actions: [],
                pesticides: [],
                moisture: "noReading",
                notes: null,
              },
            },
          ],
          hasNextPage: true,
        }),
      ],
      requests,
    );
    const client = makeHttpOperationClient(fetch);
    const expectedPesticides = new Set([pesticide]);
    const expectedOperations = [
      {
        id: Journal.parseOperationId("o1"),
        plant: Journal.parsePlantId("p1"),
        date: "2026-01-01T00:00:00Z",
        details: {
          kind: "care",
          actions: new Set(["watered", "pruned"]),
          pesticides: expectedPesticides,
          moisture: "wet",
          maybeNote: "Recovered",
        },
      },
      {
        id: Journal.parseOperationId("o2"),
        plant: Journal.parsePlantId("p1"),
        date: "2026-01-02T00:00:00Z",
        details: {
          kind: "care",
          actions: new Set(),
          pesticides: new Set(),
          moisture: "noReading",
          maybeNote: null,
        },
      },
    ];

    const operationsResult = await client.getOperations(Journal.parsePlantId("p1"), {
      offset: Journal.parseNonNegativeInt(0),
      size: Journal.parsePositiveInt(3),
    });
    const expectedResult = {
      kind: "read",
      page: { operations: expectedOperations, hasNextPage: true },
    };
    expect(operationsResult).toEqual(expectedResult);
    expect(requests[0]?.url).toContain("/operations?plantId=p1&offset=0&pageSize=3");
  });

  it("should send operation details and preserve write outcomes", async () => {
    const requests: Request[] = [];
    const buildRepotResponse = (notes: string | null) =>
      buildJsonResponse({
        id: "o1",
        plantId: "p1",
        date: "2026-01-01T00:00:00Z",
        details: {
          kind: "repot",
          substrate: [{ componentId: perliteId, share: 80 }],
          notes,
        },
      });
    const fetch = stubHttpResponses(
      [
        buildJsonResponse({ id: "logged" }, 201),
        buildJsonResponse({ message: "archived plant" }, 409),
        buildJsonResponse({ message: "operation type cannot be changed" }, 409),
        buildRepotResponse("Fresh"),
        buildRepotResponse(null),
      ],
      requests,
    );
    const client = makeHttpOperationClient(fetch);
    const care: Journal.OperationDetails = {
      kind: "care",
      actions: new Set(["watered"]),
      pesticides: new Set([Journal.parsePesticideId("00000000-0000-4000-8001-000000000003")]),
      moisture: "wet",
      maybeNote: null,
    };
    const repot: Journal.OperationDetails = {
      kind: "repot",
      substrate: Journal.makeSubstrate([
        { component: perliteId, share: Journal.parsePercentage(80) },
      ]),
      maybeNote: Journal.parseNote("Fresh"),
    };
    const expectedOperation = {
      id: Journal.parseOperationId("o1"),
      plant: Journal.parsePlantId("p1"),
      date: Journal.parseInstant("2026-01-01T00:00:00Z"),
      details: {
        kind: "repot",
        substrate: Journal.makeSubstrate([
          { component: perliteId, share: Journal.parsePercentage(80) },
        ]),
        maybeNote: Journal.parseNote("Fresh"),
      },
    };
    const careRequestBody = {
      plantId: "p1",
      date: "2026-01-01T00:00:00Z",
      details: {
        kind: "care",
        actions: ["watered"],
        pesticides: ["00000000-0000-4000-8001-000000000003"],
        moisture: "wet",
        notes: null,
      },
    };

    const logResult = await client.logOperation(
      Journal.parsePlantId("p1"),
      Journal.parseInstant("2026-01-01T00:00:00Z"),
      care,
    );
    const archivedPlantLogResult = await client.logOperation(
      Journal.parsePlantId("p1"),
      Journal.parseInstant("2026-01-01T00:00:00Z"),
      care,
    );
    const mismatchResult = await client.editOperation(Journal.parseOperationId("o1"), repot);
    const editResult = await client.editOperation(Journal.parseOperationId("o1"), repot);
    const clearedNoteEditResult = await client.editOperation(Journal.parseOperationId("o1"), repot);
    const requestedPaths = requests.map(
      (request) => `${request.method} ${new URL(request.url).pathname}`,
    );
    const actualRequests = await Promise.all(requests.map((request) => request.json()));

    const expectedLogResult = { kind: "logged", id: Journal.parseOperationId("logged") };
    const expectedPaths = [
      "POST /operations",
      "POST /operations",
      "PUT /operations/o1",
      "PUT /operations/o1",
      "PUT /operations/o1",
    ];
    const expectedRequests = [
      careRequestBody,
      careRequestBody,
      {
        kind: "repot",
        substrate: [{ componentId: perliteId, share: 80 }],
        notes: "Fresh",
      },
      {
        kind: "repot",
        substrate: [{ componentId: perliteId, share: 80 }],
        notes: "Fresh",
      },
      {
        kind: "repot",
        substrate: [{ componentId: perliteId, share: 80 }],
        notes: "Fresh",
      },
    ];
    expect(logResult).toEqual(expectedLogResult);
    expect(archivedPlantLogResult).toEqual({ kind: "plantArchived" });
    expect(mismatchResult).toEqual({ kind: "operationTypeMismatch" });
    expect(editResult).toEqual({ kind: "edited", operation: expectedOperation });
    expect(clearedNoteEditResult).toEqual({
      kind: "edited",
      operation: {
        ...expectedOperation,
        details: { ...expectedOperation.details, maybeNote: null },
      },
    });
    expect(requestedPaths).toEqual(expectedPaths);
    expect(actualRequests).toEqual(expectedRequests);
  });

  it("should translate HTTP and network failures into explicit domain failures", async () => {
    const details = {
      kind: "care" as const,
      actions: new Set<never>(),
      pesticides: new Set<never>(),
      moisture: "noReading" as const,
      maybeNote: null,
    };
    const httpFailures = makeHttpOperationClient(
      stubHttpResponses([
        buildJsonResponse({ message: "journal could not be read" }, 500),
        buildJsonResponse("invalid body", 400),
        buildJsonResponse({ message: "operation not found" }, 404),
        buildJsonResponse({ message: "journal could not be changed" }, 500),
      ]),
    );
    const reason = new Error("offline");
    const networkFailures = makeHttpOperationClient(
      stubHttpResponses(new Array<Error>(3).fill(reason)),
    );

    const readServerErrorResult = await httpFailures.getOperations(Journal.parsePlantId("p1"), {
      offset: Journal.parseNonNegativeInt(0),
      size: Journal.parsePositiveInt(3),
    });
    const logBadRequestResult = await httpFailures.logOperation(
      Journal.parsePlantId("p1"),
      Journal.parseInstant("2026-01-01T00:00:00Z"),
      details,
    );
    const editNotFoundResult = await httpFailures.editOperation(
      Journal.parseOperationId("missing"),
      details,
    );
    const editServerErrorResult = await httpFailures.editOperation(
      Journal.parseOperationId("o1"),
      details,
    );
    const offlineReadResult = await networkFailures.getOperations(Journal.parsePlantId("p1"), {
      offset: Journal.parseNonNegativeInt(0),
      size: Journal.parsePositiveInt(3),
    });
    const offlineLogResult = await networkFailures.logOperation(
      Journal.parsePlantId("p1"),
      Journal.parseInstant("2026-01-01T00:00:00Z"),
      details,
    );
    const offlineEditResult = await networkFailures.editOperation(
      Journal.parseOperationId("o1"),
      details,
    );

    expect(readServerErrorResult).toEqual({
      kind: "readFailed",
      reason: Object.assign(new Error("journal could not be read"), { status: 500 }),
    });
    expect(logBadRequestResult).toEqual({
      kind: "loggingFailed",
      reason: Object.assign(new Error("invalid body"), { status: 400 }),
    });
    expect(editNotFoundResult).toEqual({ kind: "operationMissing" });
    expect(editServerErrorResult).toEqual({
      kind: "editFailed",
      reason: Object.assign(new Error("journal could not be changed"), { status: 500 }),
    });
    expect(offlineReadResult).toEqual({ kind: "readFailed", reason });
    expect(offlineLogResult).toEqual({ kind: "loggingFailed", reason });
    expect(offlineEditResult).toEqual({ kind: "editFailed", reason });
  });

  it("should delete an operation and preserve its outcomes", async () => {
    const requests: Request[] = [];
    const reason = new Error("offline");
    const client = makeHttpOperationClient(
      stubHttpResponses(
        [
          new Response(null, { status: 204 }),
          buildJsonResponse({ message: "operation not found" }, 404),
          buildJsonResponse({ message: "cannot delete the plant's current latest repot" }, 409),
          buildJsonResponse({ message: "operation could not be deleted" }, 500),
        ],
        requests,
      ),
    );
    const offlineClient = makeHttpOperationClient(stubHttpResponses([reason]));

    const deleteResult = await client.deleteOperation(Journal.parseOperationId("o1"));
    const notFoundResult = await client.deleteOperation(Journal.parseOperationId("missing"));
    const latestRepotResult = await client.deleteOperation(Journal.parseOperationId("repot"));
    const serverErrorResult = await client.deleteOperation(Journal.parseOperationId("o1"));
    const offlineResult = await offlineClient.deleteOperation(Journal.parseOperationId("o1"));

    expect(deleteResult).toEqual({ kind: "deleted" });
    expect(notFoundResult).toEqual({ kind: "operationMissing" });
    expect(latestRepotResult).toEqual({ kind: "cannotDeleteLatestRepot" });
    expect(serverErrorResult).toEqual({
      kind: "deleteFailed",
      reason: Object.assign(new Error("operation could not be deleted"), { status: 500 }),
    });
    expect(offlineResult).toEqual({ kind: "deleteFailed", reason });
    const requestedPaths = requests.map(
      (request) => `${request.method} ${new URL(request.url).pathname}`,
    );
    expect(requestedPaths).toEqual([
      "DELETE /operations/o1",
      "DELETE /operations/missing",
      "DELETE /operations/repot",
      "DELETE /operations/o1",
    ]);
  });
});
