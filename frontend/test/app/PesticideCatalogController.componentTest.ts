import { createSignal } from "solid-js";
import { describe, expect, it } from "vitest";
import {
  type PesticideCatalogController,
  createPesticideCatalogController,
} from "../../src/app/PesticideCatalogController";
import * as Journal from "../../src/domain/Journal";
import type { PesticideClient } from "../../src/domain/PesticideCatalog";

describe("PesticideCatalogController", () => {
  const neem = buildPesticide("1", "Neem oil", "active");
  const copper = buildPesticide("2", "Copper", "active");
  const pyrethrin = buildPesticide("3", "Pyrethrin", "active");
  const renamed = buildPesticide("1", "Neem", "active");
  const archived = buildPesticide("1", "Neem oil", "archived");
  const add = (c: PesticideCatalogController) => c.add(pyrethrin.data);
  const edit = (c: PesticideCatalogController) => c.edit(neem.id, renamed.data);
  const archive = (c: PesticideCatalogController) => c.archive(neem.id);

  it.each([
    {
      act: add,
      response: { kind: "added", entry: pyrethrin },
      expected: [neem, copper, pyrethrin],
    },
    { act: edit, response: { kind: "edited", entry: renamed }, expected: [renamed, copper] },
    { act: archive, response: { kind: "archived", entry: archived }, expected: [archived, copper] },
    {
      act: add,
      response: { kind: "addFailed", reason: new Error("down") },
      expected: [neem, copper],
    },
    { act: edit, response: { kind: "pesticideArchived" }, expected: [neem, copper] },
    { act: archive, response: { kind: "alreadyArchived" }, expected: [neem, copper] },
  ] as const)("should apply only successful changes to the catalog", async (row) => {
    const [pesticides, setPesticides] = createSignal<readonly Journal.Pesticide[]>([neem, copper]);
    const controller = createPesticideCatalogController(
      () => buildClient(row.response),
      setPesticides,
    );

    const result = await row.act(controller);

    expect(result).toEqual(row.response);
    expect(pesticides()).toEqual(row.expected);
  });
});

function buildClient(response: unknown): PesticideClient {
  const respond = () => Promise.resolve(response as never);
  return { list: respond, add: respond, edit: respond, archive: respond };
}

function buildPesticide(id: string, name: string, status: Journal.PesticideStatus) {
  return {
    id: Journal.parsePesticideId(`00000000-0000-4000-8000-00000000000${id}`),
    data: { name: Journal.parsePesticideName(name), type: "insecticide", maybeInfo: null },
    status,
  } satisfies Journal.Pesticide;
}
