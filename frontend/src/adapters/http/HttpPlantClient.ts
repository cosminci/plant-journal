import type { components, paths } from "@contract";
import createClient from "openapi-fetch";
import * as Journal from "../../domain/Journal";
import type { PlantClient } from "../../domain/Plant";
import { fromWireSubstrate, toWireSubstrate } from "./Codecs";
import { coerceToError, buildHttpError } from "./HttpError";

type Wire = components["schemas"];

export const makeHttpPlantClient = (
  fetch: (request: Request) => Promise<Response> = globalThis.fetch,
): PlantClient => {
  const client = createClient<paths>({ baseUrl: globalThis.location.origin, fetch });

  return {
    async getDormancy(plantId): Promise<Journal.GetDormancyResult> {
      try {
        const { data, error, response } = await client.GET("/plants/{plantId}/dormancy", {
          params: { path: { plantId } },
        });
        return data === undefined
          ? { kind: "readFailed", reason: buildHttpError(response.status, error) }
          : { kind: "read", periods: data.periods.map(toPeriod) };
      } catch (error) {
        return { kind: "readFailed", reason: requestFailure(error) };
      }
    },
    async editDormancy(plantId, edit): Promise<Journal.EditDormancyResult> {
      try {
        const { data, error, response } = await client.PATCH("/plants/{plantId}/dormancy", {
          params: { path: { plantId } },
          body: toWireDormancyEdit(edit),
        });
        if (response.status === 422) return { kind: "invalid" };
        if (response.status === 404) return { kind: "plantMissing" };
        return data === undefined
          ? { kind: "editFailed", reason: buildHttpError(response.status, error) }
          : { kind: "edited", periods: data.periods.map(toPeriod) };
      } catch (error) {
        return { kind: "editFailed", reason: requestFailure(error) };
      }
    },
    async createPlant(details): Promise<Journal.CreatePlantResult> {
      try {
        const { data, error, response } = await client.POST("/plants", {
          body: {
            species: details.species,
            nickname: details.maybeNickname,
            location: details.location,
            substrate: toWireSubstrate(details.substrate),
          },
        });
        if (response.status === 201 && data !== undefined)
          return { kind: "created", plant: toPlant(data) };
        if (response.status === 422) return { kind: "unknownComponent" };
        if (response.status === 503)
          return { kind: "catalogReadFailed", reason: buildHttpError(response.status, error) };
        return { kind: "createFailed", reason: buildHttpError(response.status, error) };
      } catch (error) {
        return { kind: "createFailed", reason: requestFailure(error) };
      }
    },

    async getPlants(status): Promise<Journal.GetPlantsResult> {
      try {
        const { data, error, response } = await client.GET("/plants", {
          params: { query: status === undefined ? {} : { status } },
        });
        return data === undefined
          ? { kind: "readFailed", reason: buildHttpError(response.status, error) }
          : { kind: "read", plants: data.map(toPlant) };
      } catch (error) {
        return { kind: "readFailed", reason: requestFailure(error) };
      }
    },

    async getArchivedCount(): Promise<Journal.GetArchivedCountResult> {
      try {
        const { data, error, response } = await client.GET("/plants/archived/count");
        return data === undefined
          ? { kind: "readFailed", reason: buildHttpError(response.status, error) }
          : { kind: "read", count: Journal.parseNonNegativeInt(data.count) };
      } catch (error) {
        return { kind: "readFailed", reason: requestFailure(error) };
      }
    },

    async archivePlant(id): Promise<Journal.ArchivePlantResult> {
      try {
        const { error, response } = await client.PATCH("/plants/{plantId}", {
          params: { path: { plantId: id } },
          headers: { "Content-Type": "application/json-patch+json" },
          body: [{ op: "replace", path: "/details/status", value: "archived" }],
        });
        if (response.status === 204) return { kind: "archived" };
        if (response.status === 404) return { kind: "plantMissing" };
        if (response.status === 409) return { kind: "alreadyArchived" };
        return { kind: "archiveFailed", reason: buildHttpError(response.status, error) };
      } catch (error) {
        return { kind: "archiveFailed", reason: requestFailure(error) };
      }
    },

    async editPlant(plant, details): Promise<Journal.EditPlantResult> {
      try {
        const { error, response } = await client.PATCH("/plants/{plantId}", {
          params: { path: { plantId: plant } },
          headers: { "Content-Type": "application/json-patch+json" },
          body: [
            {
              op: "replace",
              path: "/details",
              value: {
                species: details.species,
                nickname: details.maybeNickname,
                location: details.location,
                substrate: toWireSubstrate(details.substrate),
              },
            },
          ],
        });
        if (response.status === 204) return { kind: "edited" };
        if (response.status === 404) return { kind: "plantMissing" };
        if (response.status === 409) return { kind: "plantArchived" };
        if (response.status === 422) return { kind: "unknownComponent" };
        if (response.status === 503)
          return { kind: "catalogReadFailed", reason: buildHttpError(response.status, error) };
        return { kind: "editFailed", reason: buildHttpError(response.status, error) };
      } catch (error) {
        return { kind: "editFailed", reason: requestFailure(error) };
      }
    },
  };
};

const toPlant = (value: Wire["Plant"]): Journal.Plant => ({
  id: Journal.parsePlantId(value.id),
  registeredAt: Journal.parseInstant(value.registeredAt),
  details: {
    species: Journal.parseSpecies(value.details.species),
    maybeNickname:
      value.details.nickname === null ? null : Journal.parseNickname(value.details.nickname),
    location: Journal.parseLocation(value.details.location),
    substrate: fromWireSubstrate(value.details.substrate),
    status: value.details.status,
  },
});

const toPeriod = (period: Wire["DormancyPeriod"]): Journal.DormancyPeriod => ({
  id: Journal.parseDormancyPeriodId(period.id),
  startedAt: Journal.parseCalendarDate(period.startedAt),
  endedAt: period.endedAt === null ? null : Journal.parseCalendarDate(period.endedAt),
});

const toWireDormancyEdit = (edit: Journal.DormancyEdit): Wire["DormancyPatchBody"] => {
  switch (edit.kind) {
    case "start":
      return { kind: "start" };
    case "end":
      return { kind: "end" };
    case "correctDates":
      return {
        kind: "correctDates",
        periods: edit.periods.map(({ id, startedAt, endedAt }) => ({ id, startedAt, endedAt })),
      };
  }
};

const requestFailure = (error: unknown): Error => coerceToError(error, "plant request failed");
