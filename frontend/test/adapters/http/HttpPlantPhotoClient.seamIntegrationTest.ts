// @vitest-environment node
import { describe, expect, it } from "vitest";
import * as Vitest from "vitest";
import { makeHttpPlantPhotoClient } from "../../../src/adapters/http/HttpPlantPhotoClient";
import * as Journal from "../../../src/domain/Journal";
import { buildJsonResponse, stubHttpResponses } from "./HttpTestSupport";

const plantId = Journal.parsePlantId("p1");
const photoId1 = Journal.parsePhotoId("00000000-0000-4000-8000-000000000031");
const uuidV4 = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;

describe("HttpPlantPhotoClient", () => {
  Vitest.beforeEach(() => {
    Vitest.vi.stubGlobal("location", new URL("http://localhost"));
  });
  Vitest.afterEach(() => {
    Vitest.vi.unstubAllGlobals();
  });

  it("should read a page of plant photos", async () => {
    const requests: Request[] = [];
    const client = makeHttpPlantPhotoClient(
      stubHttpResponses(
        [
          buildJsonResponse({
            photos: [
              { id: "00000000-0000-4000-8000-000000000031", capturedAt: "2026-05-15T10:00:00Z" },
              { id: "00000000-0000-4000-8000-000000000032", capturedAt: "2026-05-14T08:30:00Z" },
            ],
            hasNextPage: true,
          }),
        ],
        requests,
      ),
    );

    const result = await client.getPhotos(plantId, {
      offset: Journal.parseNonNegativeInt(0),
      size: Journal.parsePositiveInt(12),
    });

    const expectedPhotos = [
      {
        id: Journal.parsePhotoId("00000000-0000-4000-8000-000000000031"),
        capturedAt: Journal.parseInstant("2026-05-15T10:00:00Z"),
      },
      {
        id: Journal.parsePhotoId("00000000-0000-4000-8000-000000000032"),
        capturedAt: Journal.parseInstant("2026-05-14T08:30:00Z"),
      },
    ];
    expect(result).toEqual({
      kind: "read",
      page: { photos: expectedPhotos, hasNextPage: true },
    });
    const url = requests[0]?.url ?? "";
    expect(url).toContain("/plants/p1/photos?offset=0&pageSize=12");
  });

  it("should translate HTTP and network failures for getPhotos into explicit domain failures", async () => {
    const reason = new Error("offline");
    const httpFailure = makeHttpPlantPhotoClient(
      stubHttpResponses([buildJsonResponse({ message: "server error" }, 500)]),
    );
    const networkFailure = makeHttpPlantPhotoClient(stubHttpResponses([reason]));

    const httpResult = await httpFailure.getPhotos(plantId, {
      offset: Journal.parseNonNegativeInt(0),
      size: Journal.parsePositiveInt(12),
    });
    const networkResult = await networkFailure.getPhotos(plantId, {
      offset: Journal.parseNonNegativeInt(0),
      size: Journal.parsePositiveInt(12),
    });

    expect(httpResult).toEqual({
      kind: "readFailed",
      reason: Object.assign(new Error("server error"), { status: 500 }),
    });
    expect(networkResult).toEqual({ kind: "readFailed", reason });
  });

  it("should add a photo and return the created record", async () => {
    const requests: Request[] = [];
    const wirePhoto = {
      id: "00000000-0000-4000-8000-000000000033",
      capturedAt: "2026-09-26T12:00:00Z",
    };
    const client = makeHttpPlantPhotoClient(
      stubHttpResponses(
        [buildJsonResponse(wirePhoto, 201), buildJsonResponse(wirePhoto, 201)],
        requests,
      ),
    );
    const file = new File(["jpeg"], "photo.jpg", { type: "image/jpeg" });

    const result = await client.addPhoto(plantId, file);
    await client.addPhoto(plantId, file);

    expect(result).toEqual({
      kind: "added",
      photo: {
        id: Journal.parsePhotoId("00000000-0000-4000-8000-000000000033"),
        capturedAt: Journal.parseInstant("2026-09-26T12:00:00Z"),
      },
    });
    const [request, secondRequest] = requests;
    if (request === undefined || secondRequest === undefined) throw new Error("missing request");
    expect(request.method).toBe("POST");
    expect(request.url).toContain("/plants/p1/photos");
    const body = await request.formData();
    const uploaded = body.get("file");
    if (uploaded === null || typeof uploaded === "string") throw new Error("no file uploaded");
    expect(uploaded.name).toBe("photo.jpg");
    expect(uploaded.type).toBe("image/jpeg");
    expect(await uploaded.text()).toBe("jpeg");
    const key = body.get("idempotencyKey");
    expect(key).toMatch(uuidV4);
    expect((await secondRequest.formData()).get("idempotencyKey")).not.toBe(key);
  });

  it("should add a photo even where crypto.randomUUID is unavailable, as on an insecure origin", async () => {
    Vitest.vi.stubGlobal("crypto", {
      getRandomValues: crypto.getRandomValues.bind(crypto),
      randomUUID: undefined,
    });
    const requests: Request[] = [];
    const photo = { id: photoId1, capturedAt: Journal.parseInstant("2026-09-26T12:00:00Z") };
    const client = makeHttpPlantPhotoClient(
      stubHttpResponses([buildJsonResponse(photo, 201)], requests),
    );
    const file = new File(["jpeg"], "photo.jpg", { type: "image/jpeg" });

    const result = await client.addPhoto(plantId, file);

    expect(result).toEqual({ kind: "added", photo });
    const [request] = requests;
    if (request === undefined) throw new Error("missing upload request");
    expect((await request.formData()).get("idempotencyKey")).toMatch(uuidV4);
  });

  it("should translate photo upload failures into explicit domain results", async () => {
    const reason = new Error("offline");
    const client = makeHttpPlantPhotoClient(
      stubHttpResponses([
        buildJsonResponse({ message: "plant not found" }, 404),
        buildJsonResponse({ message: "too large" }, 413),
        buildJsonResponse({ message: "unsupported media type" }, 415),
        buildJsonResponse({ message: "server error" }, 500),
      ]),
    );
    const networkClient = makeHttpPlantPhotoClient(stubHttpResponses([reason]));
    const file = new File(["data"], "p.jpg", { type: "image/jpeg" });

    const plantMissing = await client.addPhoto(plantId, file);
    const tooLarge = await client.addPhoto(plantId, file);
    const unsupported = await client.addPhoto(plantId, file);
    const failed = await client.addPhoto(plantId, file);
    const offline = await networkClient.addPhoto(plantId, file);

    expect(plantMissing).toEqual({ kind: "plantMissing" });
    expect(tooLarge).toEqual({ kind: "tooLarge" });
    expect(unsupported).toEqual({ kind: "unsupportedMediaType" });
    expect(failed).toEqual({
      kind: "addFailed",
      reason: Object.assign(new Error("server error"), { status: 500 }),
    });
    expect(offline).toEqual({ kind: "addFailed", reason });
  });

  it("should remove a photo and preserve all outcomes", async () => {
    const requests: Request[] = [];
    const reason = new Error("offline");
    const client = makeHttpPlantPhotoClient(
      stubHttpResponses(
        [
          new Response(null, { status: 204 }),
          buildJsonResponse({ message: "photo not found" }, 404),
          buildJsonResponse({ message: "server error" }, 500),
        ],
        requests,
      ),
    );
    const offlineClient = makeHttpPlantPhotoClient(stubHttpResponses([reason]));

    const removed = await client.removePhoto(photoId1);
    const missing = await client.removePhoto(photoId1);
    const failed = await client.removePhoto(photoId1);
    const offline = await offlineClient.removePhoto(photoId1);

    expect(removed).toEqual({ kind: "removed" });
    expect(missing).toEqual({ kind: "photoMissing" });
    expect(failed).toEqual({
      kind: "removeFailed",
      reason: Object.assign(new Error("server error"), { status: 500 }),
    });
    expect(offline).toEqual({ kind: "removeFailed", reason });
    const paths = requests.map((r) => `${r.method} ${new URL(r.url).pathname}`);
    expect(paths).toEqual([
      "DELETE /photos/00000000-0000-4000-8000-000000000031",
      "DELETE /photos/00000000-0000-4000-8000-000000000031",
      "DELETE /photos/00000000-0000-4000-8000-000000000031",
    ]);
  });

  it("should derive photo content URLs for all supported variants", () => {
    const client = makeHttpPlantPhotoClient();

    expect(client.contentUrl(photoId1, "thumbnail")).toBe(
      "/photos/00000000-0000-4000-8000-000000000031/content?variant=thumbnail",
    );
    expect(client.contentUrl(photoId1, "original")).toBe(
      "/photos/00000000-0000-4000-8000-000000000031/content?variant=original",
    );
  });
});
