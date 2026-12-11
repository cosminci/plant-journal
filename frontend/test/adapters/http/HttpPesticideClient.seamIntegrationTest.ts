import { describe, expect, it } from "vitest";
import { makeHttpPesticideClient } from "../../../src/adapters/http/HttpPesticideClient";
import * as Journal from "../../../src/domain/Journal";
import { buildJsonResponse, stubHttpResponses } from "./HttpTestSupport";

const pesticideId = Journal.parsePesticideId("00000000-0000-4000-8001-000000000003");
const neem = {
  id: pesticideId,
  data: {
    name: Journal.parsePesticideName("Neem oil"),
    type: "insecticide" as const,
    maybeInfo: Journal.parsePesticideInfo("Dilute first"),
  },
  status: "active" as const,
};

describe("HttpPesticideClient", () => {
  it("should read the pesticide catalog", async () => {
    const requests: Request[] = [];
    const client = makeHttpPesticideClient(
      stubHttpResponses(
        [
          buildJsonResponse([
            {
              id: pesticideId,
              data: { name: "Neem oil", type: "insecticide", info: "Dilute first" },
              status: "active",
            },
          ]),
        ],
        requests,
      ),
    );

    const result = await client.getPesticides();
    const requestedPaths = requests.map(
      (request) => `${request.method} ${new URL(request.url).pathname}`,
    );

    expect(result).toEqual({ kind: "read", entries: [neem] });
    expect(requestedPaths).toEqual(["GET /pesticides"]);
  });

  it("should add and edit pesticides with unchanged wire bodies", async () => {
    const requests: Request[] = [];
    const client = makeHttpPesticideClient(
      stubHttpResponses(
        [
          buildJsonResponse(
            {
              id: pesticideId,
              data: { name: "Neem oil", type: "insecticide", info: "Dilute first" },
              status: "active",
            },
            201,
          ),
          buildJsonResponse({
            id: pesticideId,
            data: { name: "Neem", type: "treatment", info: null },
            status: "active",
          }),
        ],
        requests,
      ),
    );
    const editedData = {
      name: Journal.parsePesticideName("Neem"),
      type: "treatment" as const,
      maybeInfo: null,
    };

    const addResult = await client.addPesticide(neem.data);
    const editResult = await client.editPesticide(pesticideId, editedData);
    const requestedPaths = requests.map(
      (request) => `${request.method} ${new URL(request.url).pathname}`,
    );
    const requestBodies = await Promise.all(requests.map((request) => request.json()));

    expect(addResult).toEqual({ kind: "added", entry: neem });
    expect(editResult).toEqual({
      kind: "edited",
      entry: { id: pesticideId, data: editedData, status: "active" },
    });
    expect(requestedPaths).toEqual(["POST /pesticides", `PUT /pesticides/${pesticideId}`]);
    expect(requestBodies).toEqual([
      { name: "Neem oil", type: "insecticide", info: "Dilute first" },
      { name: "Neem", type: "treatment", info: null },
    ]);
  });

  it("should archive a pesticide and distinguish an unknown or already-archived one", async () => {
    const requests: Request[] = [];
    const client = makeHttpPesticideClient(
      stubHttpResponses(
        [
          buildJsonResponse({
            id: pesticideId,
            data: { name: "Neem oil", type: "insecticide", info: "Dilute first" },
            status: "archived",
          }),
          buildJsonResponse({ message: "pesticide not found" }, 404),
          buildJsonResponse({ message: "pesticide is already archived" }, 409),
        ],
        requests,
      ),
    );

    const initialResult = await client.archivePesticide(pesticideId);
    const notFoundResult = await client.archivePesticide(pesticideId);
    const conflictResult = await client.archivePesticide(pesticideId);
    const requestedPaths = requests.map(
      (request) => `${request.method} ${new URL(request.url).pathname}`,
    );

    expect(initialResult).toEqual({ kind: "archived", entry: { ...neem, status: "archived" } });
    expect(notFoundResult).toEqual({ kind: "pesticideMissing" });
    expect(conflictResult).toEqual({ kind: "alreadyArchived" });
    expect(requestedPaths).toEqual([
      `POST /pesticides/${pesticideId}/archive`,
      `POST /pesticides/${pesticideId}/archive`,
      `POST /pesticides/${pesticideId}/archive`,
    ]);
  });

  it("should distinguish missing or archived records from catalog failures", async () => {
    const client = makeHttpPesticideClient(
      stubHttpResponses([
        buildJsonResponse({ message: "pesticides could not be read" }, 500),
        buildJsonResponse({ message: "pesticide could not be saved" }, 500),
        buildJsonResponse({ message: "pesticide not found" }, 404),
        buildJsonResponse({ message: "pesticide is archived" }, 409),
        buildJsonResponse({ message: "pesticide could not be saved" }, 500),
        buildJsonResponse({ message: "pesticide could not be archived" }, 500),
      ]),
    );

    const readResult = await client.getPesticides();
    const addResult = await client.addPesticide(neem.data);
    const editNotFoundResult = await client.editPesticide(pesticideId, neem.data);
    const editConflictResult = await client.editPesticide(pesticideId, neem.data);
    const editServerErrorResult = await client.editPesticide(pesticideId, neem.data);
    const archiveResult = await client.archivePesticide(pesticideId);

    expect(readResult).toEqual({
      kind: "readFailed",
      reason: Object.assign(new Error("pesticides could not be read"), { status: 500 }),
    });
    expect(addResult).toEqual({
      kind: "addFailed",
      reason: Object.assign(new Error("pesticide could not be saved"), { status: 500 }),
    });
    expect(editNotFoundResult).toEqual({ kind: "pesticideMissing" });
    expect(editConflictResult).toEqual({ kind: "pesticideArchived" });
    expect(editServerErrorResult).toEqual({
      kind: "editFailed",
      reason: Object.assign(new Error("pesticide could not be saved"), { status: 500 }),
    });
    expect(archiveResult).toEqual({
      kind: "archiveFailed",
      reason: Object.assign(new Error("pesticide could not be archived"), { status: 500 }),
    });
  });

  it("should preserve network failure classifications", async () => {
    const reason = new Error("offline");
    const client = makeHttpPesticideClient(stubHttpResponses(new Array<Error>(4).fill(reason)));

    const readResult = await client.getPesticides();
    const addResult = await client.addPesticide(neem.data);
    const editResult = await client.editPesticide(pesticideId, neem.data);
    const archiveResult = await client.archivePesticide(pesticideId);

    expect(readResult).toEqual({ kind: "readFailed", reason });
    expect(addResult).toEqual({ kind: "addFailed", reason });
    expect(editResult).toEqual({ kind: "editFailed", reason });
    expect(archiveResult).toEqual({ kind: "archiveFailed", reason });
  });
});
