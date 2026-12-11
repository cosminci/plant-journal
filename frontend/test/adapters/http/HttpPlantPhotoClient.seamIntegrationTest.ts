// @vitest-environment node
import { describe, expect, it } from "vitest";
import * as Vitest from "vitest";
import { makeHttpPlantPhotoClient } from "../../../src/adapters/http/HttpPlantPhotoClient";
import * as Journal from "../../../src/domain/Journal";
import { buildJsonResponse, stubHttpResponses } from "./HttpTestSupport";

const plantId = Journal.parsePlantId("p1");
const photoId = Journal.parsePhotoId("00000000-0000-4000-8000-000000000031");
const uuidV4Pattern = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;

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
    const serverErrorClient = makeHttpPlantPhotoClient(
      stubHttpResponses([buildJsonResponse({ message: "server error" }, 500)]),
    );
    const offlineClient = makeHttpPlantPhotoClient(stubHttpResponses([reason]));

    const serverErrorResult = await serverErrorClient.getPhotos(plantId, {
      offset: Journal.parseNonNegativeInt(0),
      size: Journal.parsePositiveInt(12),
    });
    const offlineResult = await offlineClient.getPhotos(plantId, {
      offset: Journal.parseNonNegativeInt(0),
      size: Journal.parsePositiveInt(12),
    });

    expect(serverErrorResult).toEqual({
      kind: "readFailed",
      reason: Object.assign(new Error("server error"), { status: 500 }),
    });
    expect(offlineResult).toEqual({ kind: "readFailed", reason });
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
    const uploadedFile = body.get("file");
    if (uploadedFile === null || typeof uploadedFile === "string")
      throw new Error("no file uploaded");
    expect(uploadedFile.name).toBe("photo.jpg");
    expect(uploadedFile.type).toBe("image/jpeg");
    expect(await uploadedFile.text()).toBe("jpeg");
    const firstUploadKey = body.get("idempotencyKey");
    expect(firstUploadKey).toMatch(uuidV4Pattern);
    expect((await secondRequest.formData()).get("idempotencyKey")).not.toBe(firstUploadKey);
  });

  it("should add a photo even where crypto.randomUUID is unavailable, as on an insecure origin", async () => {
    Vitest.vi.stubGlobal("crypto", {
      getRandomValues: crypto.getRandomValues.bind(crypto),
      randomUUID: undefined,
    });
    const requests: Request[] = [];
    const photo = { id: photoId, capturedAt: Journal.parseInstant("2026-09-26T12:00:00Z") };
    const client = makeHttpPlantPhotoClient(
      stubHttpResponses([buildJsonResponse(photo, 201)], requests),
    );
    const file = new File(["jpeg"], "photo.jpg", { type: "image/jpeg" });

    const result = await client.addPhoto(plantId, file);

    expect(result).toEqual({ kind: "added", photo });
    const [request] = requests;
    if (request === undefined) throw new Error("missing upload request");
    expect((await request.formData()).get("idempotencyKey")).toMatch(uuidV4Pattern);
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

    const notFoundResult = await client.addPhoto(plantId, file);
    const payloadLimitResult = await client.addPhoto(plantId, file);
    const unsupportedMediaTypeResult = await client.addPhoto(plantId, file);
    const serverErrorResult = await client.addPhoto(plantId, file);
    const offlineResult = await networkClient.addPhoto(plantId, file);

    expect(notFoundResult).toEqual({ kind: "plantMissing" });
    expect(payloadLimitResult).toEqual({ kind: "tooLarge" });
    expect(unsupportedMediaTypeResult).toEqual({ kind: "unsupportedMediaType" });
    expect(serverErrorResult).toEqual({
      kind: "addFailed",
      reason: Object.assign(new Error("server error"), { status: 500 }),
    });
    expect(offlineResult).toEqual({ kind: "addFailed", reason });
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

    const initialResult = await client.removePhoto(photoId);
    const retryResult = await client.removePhoto(photoId);
    const serverErrorResult = await client.removePhoto(photoId);
    const offlineResult = await offlineClient.removePhoto(photoId);

    expect(initialResult).toEqual({ kind: "removed" });
    expect(retryResult).toEqual({ kind: "photoMissing" });
    expect(serverErrorResult).toEqual({
      kind: "removeFailed",
      reason: Object.assign(new Error("server error"), { status: 500 }),
    });
    expect(offlineResult).toEqual({ kind: "removeFailed", reason });
    const requestedPaths = requests.map(
      (request) => `${request.method} ${new URL(request.url).pathname}`,
    );
    expect(requestedPaths).toEqual([
      "DELETE /photos/00000000-0000-4000-8000-000000000031",
      "DELETE /photos/00000000-0000-4000-8000-000000000031",
      "DELETE /photos/00000000-0000-4000-8000-000000000031",
    ]);
  });

  it("should derive photo content URLs for all supported variants", () => {
    const client = makeHttpPlantPhotoClient();

    expect(client.contentUrl(photoId, "thumbnail")).toBe(
      "/photos/00000000-0000-4000-8000-000000000031/content?variant=thumbnail",
    );
    expect(client.contentUrl(photoId, "original")).toBe(
      "/photos/00000000-0000-4000-8000-000000000031/content?variant=original",
    );
  });
});
