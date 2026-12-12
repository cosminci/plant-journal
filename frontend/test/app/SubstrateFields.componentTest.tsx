import { render, screen, within } from "@solidjs/testing-library";
import userEvent from "@testing-library/user-event";
import { createSignal } from "solid-js";
import { describe, expect, it } from "vitest";
import { buildEditSubstrateComponentControlId } from "../../src/app/ControlIds";
import {
  type SubstratePartInput,
  SubstrateFields,
  initialSubstrateParts,
  validateSubstrateSelection,
} from "../../src/app/SubstrateFields";
import * as Journal from "../../src/domain/Journal";

describe("SubstrateFields", () => {
  it("should extend the mix with an unused active component until none is left", async () => {
    const user = userEvent.setup();
    const calls: Calls = { parts: [], requests: [] };
    buildSubstrateFields(
      calls,
      [{ component: perlite.id, share: 70 }],
      [perlite, archivedCoir, bark],
    );
    const extend = screen.getByRole("button", { name: "Extend mix" });

    await user.click(extend);

    const added = screen.getByRole("combobox", { name: "Component 2" });
    expect(
      within(added)
        .getAllByRole("option")
        .map((option) => option.textContent),
    ).toEqual(["Pine bark"]);
    expect(extend).toBeDisabled();
    expect(extend).toHaveAccessibleDescription("No unused active components are available.");
    expect(calls.parts).toEqual([
      [
        { component: perlite.id, share: 70 },
        { component: bark.id, share: 1 },
      ],
    ]);
  });

  it("should replace, reshare and remove rows of the mix", async () => {
    const user = userEvent.setup();
    const calls: Calls = { parts: [], requests: [] };
    buildSubstrateFields(
      calls,
      [
        { component: perlite.id, share: 70 },
        { component: bark.id, share: 30 },
      ],
      [perlite, bark, coir],
    );

    await user.selectOptions(screen.getByRole("combobox", { name: "Component 1" }), coir.id);
    await user.clear(screen.getByRole("spinbutton", { name: "Component 2 share" }));
    await user.type(screen.getByRole("spinbutton", { name: "Component 2 share" }), "25");
    await user.click(screen.getByRole("button", { name: "Remove component 1" }));

    expect(calls.parts.at(-1)).toEqual([{ component: bark.id, share: 25 }]);
    expect(screen.getByRole("button", { name: "Remove component 1" })).toHaveAccessibleDescription(
      "A mix needs at least one component.",
    );
  });

  it.each([
    {
      parts: [{ component: perlite.id, share: 0 }],
      error: "Each substrate share must be a whole number from 1 to 100%.",
    },
    {
      parts: [
        { component: perlite.id, share: 70 },
        { component: bark.id, share: 31 },
      ],
      error: "Substrate shares cannot total more than 100%.",
    },
  ])("should explain why an invalid mix cannot be saved: $error", ({ parts, error }) => {
    buildSubstrateFields({ parts: [], requests: [] }, parts, [perlite, bark]);

    const saveMix = screen.getByRole("button", { name: "Save mix" });

    expect(saveMix).toBeDisabled();
    expect(saveMix).toHaveAccessibleDescription(error);
  });

  it("should request catalog changes for the mix", async () => {
    const user = userEvent.setup();
    const calls: Calls = { parts: [], requests: [] };
    buildSubstrateFields(calls, [{ component: perlite.id, share: 100 }], [perlite]);

    await user.click(screen.getByRole("button", { name: "Save mix" }));
    await user.click(screen.getByRole("button", { name: "Load saved mix" }));
    await user.click(screen.getByRole("button", { name: "Define new component" }));
    await user.click(screen.getByRole("button", { name: "Edit Perlite" }));

    expect(calls.requests).toEqual([
      ["saveMix"],
      ["loadMix"],
      ["addComponent"],
      ["editComponent", perlite, buildEditSubstrateComponentControlId(0, perlite.id)],
    ]);
    expect(screen.getByRole("tooltip", { name: /Improves drainage/ })).toHaveTextContent(
      "Improves drainage. Use up to 30%.",
    );
  });

  it.each([
    { parts: [], error: "Add at least one substrate component." },
    {
      parts: [{ component: perlite.id, share: 101 }],
      error: "Each substrate share must be a whole number from 1 to 100%.",
    },
    {
      parts: [{ component: perlite.id, share: 1.5 }],
      error: "Each substrate share must be a whole number from 1 to 100%.",
    },
    {
      parts: [
        { component: perlite.id, share: 50 },
        { component: perlite.id, share: 50 },
      ],
      error: "Each substrate component can only be used once.",
    },
    { parts: [{ component: bark.id, share: 100 }], error: "Choose known substrate components." },
    {
      parts: [{ component: archivedCoir.id, share: 100 }],
      error: "Choose active substrate components.",
    },
    { parts: [{ component: perlite.id, share: 100 }], error: undefined },
  ])("should validate a selected mix against the catalog: $error", ({ parts, error }) => {
    const result = validateSubstrateSelection(parts, [perlite, archivedCoir]);

    expect(result).toBe(error);
  });

  it.each([
    { components: [archivedCoir, bark], expected: [{ component: bark.id, share: 100 }] },
    { components: [archivedCoir], expected: [] },
  ])("should start a mix from the first active component", ({ components, expected }) => {
    expect(initialSubstrateParts(components)).toEqual(expected);
  });
});

const buildComponent = (
  id: string,
  name: string,
  status: Journal.SubstrateComponentStatus,
  info: string | null,
) =>
  ({
    id: Journal.parseSubstrateComponentId(`00000000-0000-4000-8000-00000000000${id}`),
    data: {
      name: Journal.parseSubstrateComponentName(name),
      maybeInfo: info === null ? null : Journal.parseSubstrateComponentInfo(info),
    },
    status,
  }) satisfies Journal.SubstrateComponent;

const perlite = buildComponent("3", "Perlite", "active", "Improves drainage.\nUse up to 30%.");
const bark = buildComponent("4", "Pine bark", "active", null);
const coir = buildComponent("5", "Coir", "active", null);
const archivedCoir = buildComponent("6", "Old coir", "archived", null);

interface Calls {
  readonly parts: SubstratePartInput[][];
  readonly requests: unknown[][];
}

const buildSubstrateFields = (
  calls: Calls,
  initial: readonly SubstratePartInput[],
  components: readonly Journal.SubstrateComponent[],
) => {
  const [parts, setParts] = createSignal(initial);
  return render(() => (
    <SubstrateFields
      parts={parts()}
      components={components}
      onChange={(next) => {
        calls.parts.push(next);
        setParts(next);
      }}
      onAddComponent={() => calls.requests.push(["addComponent"])}
      onEditComponent={(component, returnFocusId) =>
        calls.requests.push(["editComponent", component, returnFocusId])
      }
      onSaveMix={() => calls.requests.push(["saveMix"])}
      onLoadMix={() => calls.requests.push(["loadMix"])}
    />
  ));
};
