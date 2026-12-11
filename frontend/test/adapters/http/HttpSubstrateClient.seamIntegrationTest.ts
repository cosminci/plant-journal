import { describe, expect, it } from "vitest";
import { makeHttpSubstrateClient } from "../../../src/adapters/http/HttpSubstrateClient";
import * as Journal from "../../../src/domain/Journal";
import { buildJsonResponse, stubHttpResponses } from "./HttpTestSupport";

const perliteId = Journal.parseSubstrateComponentId("00000000-0000-4000-8000-000000000003");
const perlite = {
  id: perliteId,
  data: {
    name: Journal.parseSubstrateComponentName("Perlite"),
    maybeInfo: Journal.parseSubstrateComponentInfo("Adds drainage"),
  },
  status: "active" as const,
};

const mixId = Journal.parseSubstrateMixId("00000000-0000-4000-8000-000000000004");
const mixSubstrate = Journal.makeSubstrate([
  { component: perliteId, share: Journal.parsePercentage(100) },
]);
const mix = {
  id: mixId,
  name: Journal.parseSubstrateMixName("Standard mix"),
  maybeNotes: Journal.parseSubstrateMixNotes("Works well for aroids"),
  substrate: mixSubstrate,
};

describe("HttpSubstrateClient", () => {
  it("should read substrate components at their resource path", async () => {
    const requests: Request[] = [];
    const client = makeHttpSubstrateClient(
      stubHttpResponses(
        [
          buildJsonResponse([
            {
              id: perliteId,
              data: { name: "Perlite", info: "Adds drainage" },
              status: "active",
            },
          ]),
        ],
        requests,
      ),
    );

    const result = await client.getSubstrateComponents();
    const requestedPaths = requests.map(
      (request) => `${request.method} ${new URL(request.url).pathname}`,
    );

    expect(result).toEqual({ kind: "read", entries: [perlite] });
    expect(requestedPaths).toEqual(["GET /substrates/components"]);
  });

  it("should add and edit substrate components with the same wire representations", async () => {
    const requests: Request[] = [];
    const client = makeHttpSubstrateClient(
      stubHttpResponses(
        [
          buildJsonResponse(
            { id: perliteId, data: { name: "Perlite", info: "Adds drainage" }, status: "active" },
            201,
          ),
          buildJsonResponse({
            id: perliteId,
            data: { name: "Fine perlite", info: null },
            status: "active",
          }),
        ],
        requests,
      ),
    );
    const editedData = {
      name: Journal.parseSubstrateComponentName("Fine perlite"),
      maybeInfo: null,
    };

    const addResult = await client.addSubstrateComponent(perlite.data);
    const editResult = await client.editSubstrateComponent(perliteId, editedData);
    const requestedPaths = requests.map(
      (request) => `${request.method} ${new URL(request.url).pathname}`,
    );
    const requestBodies = await Promise.all(requests.map((request) => request.json()));

    expect(addResult).toEqual({ kind: "added", entry: perlite });
    expect(editResult).toEqual({
      kind: "edited",
      entry: { id: perliteId, data: editedData, status: "active" },
    });
    expect(requestedPaths).toEqual([
      "POST /substrates/components",
      `PUT /substrates/components/${perliteId}`,
    ]);
    expect(requestBodies).toEqual([
      { name: "Perlite", info: "Adds drainage" },
      { name: "Fine perlite", info: null },
    ]);
  });

  it("should archive a substrate component and distinguish an unknown or already-archived one", async () => {
    const requests: Request[] = [];
    const client = makeHttpSubstrateClient(
      stubHttpResponses(
        [
          buildJsonResponse({
            id: perliteId,
            data: { name: "Perlite", info: "Adds drainage" },
            status: "archived",
          }),
          buildJsonResponse({ message: "substrate component not found" }, 404),
          buildJsonResponse({ message: "substrate component is already archived" }, 409),
        ],
        requests,
      ),
    );

    const initialResult = await client.archiveSubstrateComponent(perliteId);
    const notFoundResult = await client.archiveSubstrateComponent(perliteId);
    const conflictResult = await client.archiveSubstrateComponent(perliteId);
    const requestedPaths = requests.map(
      (request) => `${request.method} ${new URL(request.url).pathname}`,
    );

    expect(initialResult).toEqual({ kind: "archived", entry: { ...perlite, status: "archived" } });
    expect(notFoundResult).toEqual({ kind: "componentMissing" });
    expect(conflictResult).toEqual({ kind: "alreadyArchived" });
    expect(requestedPaths).toEqual([
      `POST /substrates/components/${perliteId}/archive`,
      `POST /substrates/components/${perliteId}/archive`,
      `POST /substrates/components/${perliteId}/archive`,
    ]);
  });

  it("should distinguish missing or archived records from catalog failures", async () => {
    const client = makeHttpSubstrateClient(
      stubHttpResponses([
        buildJsonResponse({ message: "substrate components could not be read" }, 500),
        buildJsonResponse({ message: "substrate component could not be saved" }, 500),
        buildJsonResponse({ message: "substrate component not found" }, 404),
        buildJsonResponse({ message: "substrate component is archived" }, 409),
        buildJsonResponse({ message: "substrate component could not be saved" }, 500),
        buildJsonResponse({ message: "substrate component could not be archived" }, 500),
      ]),
    );

    const readResult = await client.getSubstrateComponents();
    const addResult = await client.addSubstrateComponent(perlite.data);
    const editNotFoundResult = await client.editSubstrateComponent(perliteId, perlite.data);
    const editConflictResult = await client.editSubstrateComponent(perliteId, perlite.data);
    const editServerErrorResult = await client.editSubstrateComponent(perliteId, perlite.data);
    const archiveResult = await client.archiveSubstrateComponent(perliteId);

    expect(readResult).toEqual({
      kind: "readFailed",
      reason: Object.assign(new Error("substrate components could not be read"), { status: 500 }),
    });
    expect(addResult).toEqual({
      kind: "addFailed",
      reason: Object.assign(new Error("substrate component could not be saved"), { status: 500 }),
    });
    expect(editNotFoundResult).toEqual({ kind: "componentMissing" });
    expect(editConflictResult).toEqual({ kind: "componentArchived" });
    expect(editServerErrorResult).toEqual({
      kind: "editFailed",
      reason: Object.assign(new Error("substrate component could not be saved"), { status: 500 }),
    });
    expect(archiveResult).toEqual({
      kind: "archiveFailed",
      reason: Object.assign(new Error("substrate component could not be archived"), {
        status: 500,
      }),
    });
  });

  it("should surface network failures without reporting a successful catalog edit", async () => {
    const reason = new Error("offline");
    const client = makeHttpSubstrateClient(stubHttpResponses(new Array<Error>(4).fill(reason)));

    const readResult = await client.getSubstrateComponents();
    const addResult = await client.addSubstrateComponent(perlite.data);
    const editResult = await client.editSubstrateComponent(perliteId, perlite.data);
    const archiveResult = await client.archiveSubstrateComponent(perliteId);

    expect(readResult).toEqual({ kind: "readFailed", reason });
    expect(addResult).toEqual({ kind: "addFailed", reason });
    expect(editResult).toEqual({ kind: "editFailed", reason });
    expect(archiveResult).toEqual({ kind: "archiveFailed", reason });
  });

  it("should read substrate mixes at their resource path", async () => {
    const requests: Request[] = [];
    const noNotesMixId = Journal.parseSubstrateMixId("00000000-0000-4000-8000-000000000005");
    const noNotesMix = {
      id: noNotesMixId,
      name: Journal.parseSubstrateMixName("Bare mix"),
      maybeNotes: null,
      substrate: mixSubstrate,
    };
    const client = makeHttpSubstrateClient(
      stubHttpResponses(
        [
          buildJsonResponse([
            {
              id: mixId,
              name: "Standard mix",
              notes: "Works well for aroids",
              substrate: [{ componentId: perliteId, share: 100 }],
            },
            {
              id: noNotesMixId,
              name: "Bare mix",
              notes: null,
              substrate: [{ componentId: perliteId, share: 100 }],
            },
          ]),
        ],
        requests,
      ),
    );

    const result = await client.getSubstrateMixes();
    const requestedPaths = requests.map(
      (request) => `${request.method} ${new URL(request.url).pathname}`,
    );

    expect(result).toEqual({ kind: "read", entries: [mix, noNotesMix] });
    expect(requestedPaths).toEqual(["GET /substrates/mixes"]);
  });

  it("should add a substrate mix with the wire componentId field", async () => {
    const requests: Request[] = [];
    const client = makeHttpSubstrateClient(
      stubHttpResponses(
        [
          buildJsonResponse(
            {
              id: mixId,
              name: "Standard mix",
              notes: "Works well for aroids",
              substrate: [{ componentId: perliteId, share: 100 }],
            },
            201,
          ),
          buildJsonResponse(
            { message: "a substrate mix with these components already exists" },
            409,
          ),
        ],
        requests,
      ),
    );
    const mixRequestBody = {
      name: "Standard mix",
      notes: "Works well for aroids",
      substrate: [{ componentId: perliteId, share: 100 }],
    };

    const initialResult = await client.addSubstrateMix(mix.name, mix.maybeNotes, mixSubstrate);
    const retryResult = await client.addSubstrateMix(mix.name, mix.maybeNotes, mixSubstrate);
    const requestedPaths = requests.map(
      (request) => `${request.method} ${new URL(request.url).pathname}`,
    );
    const requestBodies = await Promise.all(requests.map((request) => request.json()));

    expect(initialResult).toEqual({ kind: "added", entry: mix });
    expect(retryResult).toEqual({ kind: "duplicateSubstrate" });
    expect(requestedPaths).toEqual(["POST /substrates/mixes", "POST /substrates/mixes"]);
    expect(requestBodies).toEqual([mixRequestBody, mixRequestBody]);
  });

  it("should retain storage failure outcomes for substrate mixes", async () => {
    const client = makeHttpSubstrateClient(
      stubHttpResponses([
        buildJsonResponse({ message: "substrate mixes could not be read" }, 500),
        buildJsonResponse({ message: "substrate mix could not be saved" }, 500),
        buildJsonResponse({ message: "substrate mix could not be deleted" }, 500),
      ]),
    );

    const readResult = await client.getSubstrateMixes();
    const addResult = await client.addSubstrateMix(mix.name, mix.maybeNotes, mixSubstrate);
    const deleteResult = await client.deleteSubstrateMix(mixId);

    expect(readResult).toEqual({
      kind: "readFailed",
      reason: Object.assign(new Error("substrate mixes could not be read"), { status: 500 }),
    });
    expect(addResult).toEqual({
      kind: "addFailed",
      reason: Object.assign(new Error("substrate mix could not be saved"), { status: 500 }),
    });
    expect(deleteResult).toEqual({
      kind: "deleteFailed",
      reason: Object.assign(new Error("substrate mix could not be deleted"), { status: 500 }),
    });
  });

  it("should delete a substrate mix at its resource path", async () => {
    const requests: Request[] = [];
    const client = makeHttpSubstrateClient(
      stubHttpResponses([new Response(null, { status: 204 })], requests),
    );

    const result = await client.deleteSubstrateMix(mixId);
    const requestedPaths = requests.map(
      (request) => `${request.method} ${new URL(request.url).pathname}`,
    );

    expect(result).toEqual({ kind: "deleted" });
    expect(requestedPaths).toEqual([`DELETE /substrates/mixes/${mixId}`]);
  });

  it("should surface network failures for substrate mix operations", async () => {
    const reason = new Error("offline");
    const client = makeHttpSubstrateClient(stubHttpResponses(new Array<Error>(3).fill(reason)));

    const readResult = await client.getSubstrateMixes();
    const addResult = await client.addSubstrateMix(mix.name, mix.maybeNotes, mixSubstrate);
    const deleteResult = await client.deleteSubstrateMix(mixId);

    expect(readResult).toEqual({ kind: "readFailed", reason });
    expect(addResult).toEqual({ kind: "addFailed", reason });
    expect(deleteResult).toEqual({ kind: "deleteFailed", reason });
  });
});
