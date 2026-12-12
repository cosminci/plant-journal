import { render, screen, waitFor, within } from "@solidjs/testing-library";
import userEvent from "@testing-library/user-event";
import { describe, expect, it } from "vitest";
import { buildDeleteSubstrateMixControlId } from "../../src/app/ControlIds";
import { DeleteSubstrateMixConfirmation } from "../../src/app/DeleteSubstrateMixConfirmation";
import * as Journal from "../../src/domain/Journal";

describe("DeleteSubstrateMixConfirmation", () => {
  it.each([
    { control: "Delete permanently", expected: ["confirm"] },
    { control: "Cancel", expected: ["cancel"] },
  ])("should ask to delete the named mix and report $control", async ({ control, expected }) => {
    const user = userEvent.setup();
    const calls: string[] = [];
    buildDeleteSubstrateMixConfirmation(calls);
    const dialog = screen.getByRole("alertdialog", { name: "Delete Standard mix" });

    await user.click(within(dialog).getByRole("button", { name: control }));

    expect(dialog).toHaveTextContent("This removes the saved mix permanently.");
    expect(calls).toEqual(expected);
  });

  it("should return focus to the mix's own delete control", async () => {
    const opener = document.body.appendChild(document.createElement("button"));
    opener.id = buildDeleteSubstrateMixControlId(mix.id);
    opener.focus();
    const confirmation = buildDeleteSubstrateMixConfirmation([]);

    confirmation.unmount();

    await waitFor(() => {
      expect(opener).toHaveFocus();
    });
    opener.remove();
  });
});

const mix: Journal.SubstrateMix = {
  id: Journal.parseSubstrateMixId("00000000-0000-4000-8000-000000000009"),
  name: Journal.parseSubstrateMixName("Standard mix"),
  maybeNotes: null,
  substrate: Journal.makeSubstrate([
    {
      component: Journal.parseSubstrateComponentId("00000000-0000-4000-8000-000000000003"),
      share: Journal.parsePercentage(100),
    },
  ]),
};

const buildDeleteSubstrateMixConfirmation = (calls: string[]) =>
  render(() => (
    <DeleteSubstrateMixConfirmation
      mix={mix}
      completed={false}
      onConfirm={() => Promise.resolve(void calls.push("confirm"))}
      onCancel={() => calls.push("cancel")}
    />
  ));
