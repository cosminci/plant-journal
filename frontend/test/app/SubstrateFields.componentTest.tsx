import * as Testing from "@solidjs/testing-library";
import userEvent from "@testing-library/user-event";
import { createSignal } from "solid-js";
import { describe, expect, it } from "vitest";
import { SubstrateFields } from "../../src/app/SubstrateFields";
import type { SubstratePartInput } from "../../src/app/SubstrateFields";
import * as Journal from "../../src/domain/Journal";

describe("SubstrateFields", () => {
  it("should edit shares and prevent duplicate components while extending and removing rows", async () => {
    const perlite = buildComponent("00000000-0000-4000-8000-000000000003", "Perlite");
    const bark = buildComponent("00000000-0000-4000-8000-000000000004", "Pine bark");
    const user = userEvent.setup();
    const [parts, setParts] = createSignal<readonly SubstratePartInput[]>([
      { component: perlite.id, share: 100 },
    ]);
    Testing.render(() => (
      <SubstrateFields
        parts={parts()}
        components={[perlite, bark]}
        onChange={setParts}
        onAddComponent={() => undefined}
        onEditComponent={() => undefined}
        onSaveMix={() => undefined}
        onLoadMix={() => undefined}
      />
    ));

    const component = Testing.screen.getByRole("combobox", { name: "Component 1" });
    await user.selectOptions(component, bark.id);
    expect(parts()).toEqual([{ component: bark.id, share: 100 }]);
    await user.selectOptions(component, perlite.id);
    expect(parts()).toEqual([{ component: perlite.id, share: 100 }]);
    const extend = Testing.screen.getByRole("button", { name: "Extend mix" });
    await user.click(extend);

    const second = Testing.screen.getByRole("combobox", { name: "Component 2" });
    expect(second).toHaveValue(bark.id);
    expect(Testing.within(second).getAllByRole("option")).toHaveLength(1);
    expect(parts()).toEqual([
      { component: perlite.id, share: 100 },
      { component: bark.id, share: 1 },
    ]);
    expect(extend).toBeDisabled();
    await user.click(extend);
    expect(Testing.screen.queryByRole("combobox", { name: "Component 3" })).toBeNull();
    expect(Testing.screen.getByRole("button", { name: "Save mix" })).toBeDisabled();
    expect(Testing.screen.getByRole("button", { name: "Save mix" })).toHaveAccessibleDescription(
      "Substrate shares cannot total more than 100%.",
    );
    const share = Testing.screen.getByRole("spinbutton", { name: "Component 1 share" });
    await user.clear(share);
    await user.type(share, "80");
    expect(parts()).toEqual([
      { component: perlite.id, share: 80 },
      { component: bark.id, share: 1 },
    ]);
    expect(Testing.screen.getByRole("button", { name: "Save mix" })).toBeEnabled();
    await user.click(Testing.screen.getByRole("button", { name: "Remove component 2" }));
    expect(parts()).toEqual([{ component: perlite.id, share: 80 }]);
    expect(Testing.screen.queryByRole("combobox", { name: "Component 2" })).toBeNull();
    expect(extend).toBeEnabled();
    expect(Testing.screen.getByRole("button", { name: "Remove component 1" })).toBeDisabled();
  });

  it("should show selected component information without redundant field labels", () => {
    const perlite = {
      ...buildComponent("00000000-0000-4000-8000-000000000003", "Perlite"),
      data: {
        name: Journal.parseSubstrateComponentName("Perlite"),
        maybeInfo: Journal.parseSubstrateComponentInfo("Improves drainage.\nUse up to 30%."),
      },
    };

    Testing.render(() => (
      <SubstrateFields
        parts={[{ component: perlite.id, share: 100 }]}
        components={[perlite]}
        onChange={() => undefined}
        onAddComponent={() => undefined}
        onEditComponent={() => undefined}
        onSaveMix={() => undefined}
        onLoadMix={() => undefined}
      />
    ));

    expect(Testing.screen.getByRole("tooltip", { name: /Improves drainage/ })).toHaveTextContent(
      "Improves drainage. Use up to 30%.",
    );
    expect(Testing.screen.queryByText("Component", { exact: true })).not.toBeInTheDocument();
    expect(Testing.screen.queryByText("Share", { exact: true })).not.toBeInTheDocument();
    expect(Testing.screen.getByText("%")).toBeInTheDocument();
  });
});

function buildComponent(id: string, name: string): Journal.SubstrateComponent {
  return {
    id: Journal.parseSubstrateComponentId(id),
    data: { name: Journal.parseSubstrateComponentName(name), maybeInfo: null },
    status: "active",
  };
}
