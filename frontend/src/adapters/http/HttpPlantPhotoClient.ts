import type { components, paths } from "@contract";
import createClient from "openapi-fetch";
import * as Journal from "../../domain/Journal";
import type { PlantPhotoClient } from "../../domain/PlantPhoto";
import { coerceToError, buildHttpError } from "./HttpError";

const photosPath = "/plants/{plantId}/photos";
type PhotosPath = paths[typeof photosPath];
type PhotoUpload = Omit<components["schemas"]["PhotoUploadPart"], "file"> & { readonly file: File };
type PhotoPaths = Omit<paths, typeof photosPath> & {
  [photosPath]: Omit<PhotosPath, "post"> & {
    post: Omit<PhotosPath["post"], "requestBody"> & {
      requestBody: { content: { "multipart/form-data": PhotoUpload } };
    };
  };
};

export const makeHttpPlantPhotoClient = (
  fetch: (request: Request) => Promise<Response> = globalThis.fetch,
): PlantPhotoClient => {
  const client = createClient<PhotoPaths>({ baseUrl: globalThis.location.origin, fetch });

  return {
    contentUrl: (id, variant) => `/photos/${String(id)}/content?variant=${variant}`,
    async getPhotos(plant, window): Promise<Journal.GetPhotosResult> {
      try {
        const { data, error, response } = await client.GET(photosPath, {
          params: {
            path: { plantId: plant },
            query: { offset: window.offset, pageSize: window.size },
          },
        });
        return data === undefined
          ? { kind: "readFailed", reason: buildHttpError(response.status, error) }
          : {
              kind: "read",
              page: {
                photos: data.photos.map(toPlantPhoto),
                hasNextPage: data.hasNextPage,
              },
            };
      } catch (error) {
        return { kind: "readFailed", reason: requestFailure(error) };
      }
    },

    async addPhoto(plant, file): Promise<Journal.AddPhotoResult> {
      try {
        const { data, error, response } = await client.POST(photosPath, {
          params: { path: { plantId: plant } },
          body: { file, idempotencyKey: generateIdempotencyKey() },
          bodySerializer: ({ file: upload, idempotencyKey }) => {
            const form = new FormData();
            form.append("file", upload);
            form.append("idempotencyKey", idempotencyKey);
            return form;
          },
        });
        if (data !== undefined) return { kind: "added", photo: toPlantPhoto(data) };
        if (response.status === 404) return { kind: "plantMissing" };
        if (response.status === 413) return { kind: "tooLarge" };
        if (response.status === 415) return { kind: "unsupportedMediaType" };
        return { kind: "addFailed", reason: buildHttpError(response.status, error) };
      } catch (error) {
        return { kind: "addFailed", reason: requestFailure(error) };
      }
    },

    async removePhoto(photo): Promise<Journal.RemovePhotoResult> {
      try {
        const { error, response } = await client.DELETE("/photos/{photoId}", {
          params: { path: { photoId: photo } },
        });
        if (response.status === 204) return { kind: "removed" };
        if (response.status === 404) return { kind: "photoMissing" };
        return { kind: "removeFailed", reason: buildHttpError(response.status, error) };
      } catch (error) {
        return { kind: "removeFailed", reason: requestFailure(error) };
      }
    },
  };
};

const toPlantPhoto = (value: components["schemas"]["PhotoItem"]): Journal.PlantPhoto => ({
  id: Journal.parsePhotoId(value.id),
  capturedAt: Journal.parseInstant(value.capturedAt),
});

const requestFailure = (error: unknown): Error => coerceToError(error, "photo request failed");

// crypto.randomUUID() is restricted to secure contexts (HTTPS or localhost); this app is also used
// over plain HTTP on the local network, so the idempotency key is built from getRandomValues, which
// carries no such restriction, instead.
const generateIdempotencyKey = (): string => {
  const bytes = Array.from(crypto.getRandomValues(new Uint8Array(16)), (byte, index) => {
    if (index === 6) return (byte & 0x0f) | 0x40;
    if (index === 8) return (byte & 0x3f) | 0x80;
    return byte;
  });
  const hex = bytes.map((byte) => byte.toString(16).padStart(2, "0")).join("");
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
};
