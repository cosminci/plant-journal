import { type Setter, createSignal } from "solid-js";
import { describe, expect, it } from "vitest";
import {
  type SubstrateCatalogController,
  createSubstrateCatalogController,
} from "../../src/app/SubstrateCatalogController";
import * as Journal from "../../src/domain/Journal";
import type { SubstrateClient } from "../../src/domain/SubstrateCatalog";

describe("SubstrateCatalogController", () => {
  it.each([
    { act: add, response: { kind: "added", entry: bark }, expected: [[perlite, bark], [airy]] },
    { act: edit, response: { kind: "edited", entry: renamed }, expected: [[renamed], [airy]] },
    {
      act: archive,
      response: { kind: "archived", entry: archived },
      expected: [[archived], [airy]],
    },
    {
      act: addMix,
      response: { kind: "added", entry: chunky },
      expected: [[perlite], [airy, chunky]],
    },
    { act: add, response: { kind: "addFailed", reason: Error() }, expected: [[perlite], [airy]] },
    { act: edit, response: { kind: "componentArchived" }, expected: [[perlite], [airy]] },
    { act: archive, response: { kind: "alreadyArchived" }, expected: [[perlite], [airy]] },
    { act: addMix, response: { kind: "duplicateSubstrate" }, expected: [[perlite], [airy]] },
  ] as const)("should apply only successful changes to the catalog", async (row) => {
    const [components, setComponents] = createSignal<readonly Journal.SubstrateComponent[]>([
      perlite,
    ]);
    const [mixes, setMixes] = createSignal<readonly Journal.SubstrateMix[]>([airy]);
    const controller = buildController(Promise.resolve(row.response), setComponents, setMixes);

    const result = await row.act(controller);

    expect(result).toEqual(row.response);
    expect([components(), mixes()]).toEqual(row.expected);
  });

  it("should remove a deleted mix from the catalog", async () => {
    const [, setComponents] = createSignal<readonly Journal.SubstrateComponent[]>([]);
    const [mixes, setMixes] = createSignal<readonly Journal.SubstrateMix[]>([airy, chunky]);
    const controller = buildController(
      Promise.resolve({ kind: "deleted" }),
      setComponents,
      setMixes,
    );

    const message = await controller.deleteSubstrateMix(airy);

    expect(message).toBeUndefined();
    expect(mixes()).toEqual([chunky]);
  });

  it.each([
    {
      failure: "a delete failure",
      response: () => Promise.resolve({ kind: "deleteFailed", reason: Error() }),
    },
    { failure: "a rejected request", response: () => Promise.reject(new Error("offline")) },
  ])("should keep the mix and explain $failure", async ({ response }) => {
    const [, setComponents] = createSignal<readonly Journal.SubstrateComponent[]>([]);
    const [mixes, setMixes] = createSignal<readonly Journal.SubstrateMix[]>([airy, chunky]);
    const controller = buildController(response(), setComponents, setMixes);

    const message = await controller.deleteSubstrateMix(airy);

    expect(message).toBe("The mix could not be deleted.");
    expect(mixes()).toEqual([airy, chunky]);
  });
});

const perlite = componentOf("1", "Perlite", "active");
const bark = componentOf("2", "Bark", "active");
const renamed = componentOf("1", "Coarse perlite", "active");
const archived = componentOf("1", "Perlite", "archived");
const perliteOnly = Journal.makeSubstrate([
  { component: perlite.id, share: Journal.parsePercentage(100) },
]);
const airy = mixOf("3", "Airy", perliteOnly);
const chunky = mixOf("4", "Chunky", perliteOnly);

const add = (c: SubstrateCatalogController) => c.addSubstrateComponent(bark.data);
const edit = (c: SubstrateCatalogController) => c.editSubstrateComponent(perlite.id, renamed.data);
const archive = (c: SubstrateCatalogController) => c.archiveSubstrateComponent(perlite.id);
const addMix = (c: SubstrateCatalogController) => c.addSubstrateMix(chunky.name, null, perliteOnly);

function componentOf(id: string, name: string, status: Journal.SubstrateComponentStatus) {
  return {
    id: Journal.parseSubstrateComponentId(`00000000-0000-4000-8000-00000000000${id}`),
    data: { name: Journal.parseSubstrateComponentName(name), maybeInfo: null },
    status,
  } satisfies Journal.SubstrateComponent;
}

function mixOf(id: string, name: string, substrate: Journal.Substrate): Journal.SubstrateMix {
  return {
    id: Journal.parseSubstrateMixId(`00000000-0000-4000-8000-00000000000${id}`),
    name: Journal.parseSubstrateMixName(name),
    maybeNotes: null,
    substrate,
  };
}

function buildController(
  response: Promise<unknown>,
  setComponents: Setter<readonly Journal.SubstrateComponent[]>,
  setMixes: Setter<readonly Journal.SubstrateMix[]>,
): SubstrateCatalogController {
  const call = () => response as never;
  const client: SubstrateClient = {
    getSubstrateComponents: call,
    addSubstrateComponent: call,
    editSubstrateComponent: call,
    archiveSubstrateComponent: call,
    getSubstrateMixes: call,
    addSubstrateMix: call,
    deleteSubstrateMix: call,
  };
  return createSubstrateCatalogController(() => client, setComponents, setMixes);
}
