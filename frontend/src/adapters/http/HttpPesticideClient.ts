import type { components, paths } from "@contract";
import createClient from "openapi-fetch";
import * as Journal from "../../domain/Journal";
import type { PesticideClient } from "../../domain/PesticideCatalog";
import { coerceToError, buildHttpError } from "./HttpError";

type Wire = components["schemas"];

export const makeHttpPesticideClient = (
  fetch: (request: Request) => Promise<Response> = globalThis.fetch,
): PesticideClient => {
  const client = createClient<paths>({ baseUrl: globalThis.location.origin, fetch });

  return {
    async list(): Promise<Journal.CatalogReadResult<Journal.Pesticide>> {
      try {
        const { data: wirePesticides, error, response } = await client.GET("/pesticides");
        return wirePesticides === undefined
          ? { kind: "readFailed", reason: buildHttpError(response.status, error) }
          : { kind: "read", entries: wirePesticides.map(toPesticide) };
      } catch (error) {
        return { kind: "readFailed", reason: requestFailure(error) };
      }
    },

    async add(data: Journal.PesticideData): Promise<Journal.CatalogAddResult<Journal.Pesticide>> {
      try {
        const {
          data: wirePesticide,
          error,
          response,
        } = await client.POST("/pesticides", {
          body: toWirePesticideData(data),
        });
        return wirePesticide === undefined
          ? { kind: "addFailed", reason: buildHttpError(response.status, error) }
          : { kind: "added", entry: toPesticide(wirePesticide) };
      } catch (error) {
        return { kind: "addFailed", reason: requestFailure(error) };
      }
    },

    async edit(id, data): Promise<Journal.PesticideEditResult> {
      try {
        const {
          data: wirePesticide,
          error,
          response,
        } = await client.PUT("/pesticides/{pesticideId}", {
          params: { path: { pesticideId: id } },
          body: toWirePesticideData(data),
        });
        if (wirePesticide !== undefined)
          return { kind: "edited", entry: toPesticide(wirePesticide) };
        if (response.status === 404) return { kind: "pesticideMissing" };
        if (response.status === 409) return { kind: "pesticideArchived" };
        return { kind: "editFailed", reason: buildHttpError(response.status, error) };
      } catch (error) {
        return { kind: "editFailed", reason: requestFailure(error) };
      }
    },

    async archive(id): Promise<Journal.PesticideArchiveResult> {
      try {
        const {
          data: wirePesticide,
          error,
          response,
        } = await client.POST("/pesticides/{pesticideId}/archive", {
          params: { path: { pesticideId: id } },
        });
        if (wirePesticide !== undefined)
          return { kind: "archived", entry: toPesticide(wirePesticide) };
        if (response.status === 404) return { kind: "pesticideMissing" };
        if (response.status === 409) return { kind: "alreadyArchived" };
        return { kind: "archiveFailed", reason: buildHttpError(response.status, error) };
      } catch (error) {
        return { kind: "archiveFailed", reason: requestFailure(error) };
      }
    },
  };
};

const toPesticide = (wirePesticide: Wire["Pesticide"]): Journal.Pesticide => ({
  id: Journal.parsePesticideId(wirePesticide.id),
  data: {
    name: Journal.parsePesticideName(wirePesticide.data.name),
    type: wirePesticide.data.type,
    maybeInfo:
      wirePesticide.data.info === null ? null : Journal.parsePesticideInfo(wirePesticide.data.info),
  },
  status: wirePesticide.status,
});

const toWirePesticideData = (data: Journal.PesticideData): Wire["PesticideData"] => ({
  name: data.name,
  type: data.type,
  info: data.maybeInfo,
});

const requestFailure = (error: unknown): Error => coerceToError(error, "pesticide request failed");
