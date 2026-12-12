import { type Setter, createSignal } from "solid-js";
import { describe, expect, it } from "vitest";
import {
  type PesticideCatalogController,
  createPesticideCatalogController,
} from "../../src/app/PesticideCatalogController";
import * as Journal from "../../src/domain/Journal";
import type { PesticideClient } from "../../src/domain/PesticideCatalog";

describe("PesticideCatalogController", () => {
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
    const controller = buildController(Promise.resolve(row.response), setPesticides);

    const result = await row.act(controller);

    expect(result).toEqual(row.response);
    expect(pesticides()).toEqual(row.expected);
  });
});

const neem = pesticideOf("1", "Neem oil", "active");
const copper = pesticideOf("2", "Copper", "active");
const pyrethrin = pesticideOf("3", "Pyrethrin", "active");
const renamed = pesticideOf("1", "Neem", "active");
const archived = pesticideOf("1", "Neem oil", "archived");
const add = (c: PesticideCatalogController) => c.add(pyrethrin.data);
const edit = (c: PesticideCatalogController) => c.edit(neem.id, renamed.data);
const archive = (c: PesticideCatalogController) => c.archive(neem.id);

function pesticideOf(id: string, name: string, status: Journal.PesticideStatus) {
  return {
    id: Journal.parsePesticideId(`00000000-0000-4000-8000-00000000000${id}`),
    data: { name: Journal.parsePesticideName(name), type: "insecticide", maybeInfo: null },
    status,
  } satisfies Journal.Pesticide;
}

function buildController(
  response: Promise<unknown>,
  setPesticides: Setter<readonly Journal.Pesticide[]>,
): PesticideCatalogController {
  const call = () => response as never;
  const client: PesticideClient = { list: call, add: call, edit: call, archive: call };
  return createPesticideCatalogController(() => client, setPesticides);
}
