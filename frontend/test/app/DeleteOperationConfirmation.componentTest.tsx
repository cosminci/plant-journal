import { render, screen, waitFor, within } from "@solidjs/testing-library";
import userEvent from "@testing-library/user-event";
import { describe, expect, it } from "vitest";
import { buildDeleteOperationControlId } from "../../src/app/ControlIds";
import { DeleteOperationConfirmation } from "../../src/app/DeleteOperationConfirmation";
import * as Journal from "../../src/domain/Journal";

describe("DeleteOperationConfirmation", () => {
  it.each([
    { control: "Delete permanently", expected: ["confirm"] },
    { control: "Cancel", expected: ["cancel"] },
  ])("should report $control for the dated operation", async ({ control, expected }) => {
    const user = userEvent.setup();
    const calls: string[] = [];
    buildDeleteOperationConfirmation(calls, false);
    const dialog = screen.getByRole("alertdialog", {
      name: "Delete this Repot operation from 03.03.2026",
    });

    await user.click(within(dialog).getByRole("button", { name: control }));

    expect(dialog).toHaveTextContent("from the plant's history permanently");
    expect(calls).toEqual(expected);
  });

  it.each([
    { completed: false, focused: true },
    { completed: true, focused: false },
  ])(
    "should refocus the delete control: $focused when completed: $completed",
    async ({ completed, focused }) => {
      const opener = document.body.appendChild(document.createElement("button"));
      opener.id = buildDeleteOperationControlId(repot.id);
      opener.focus();
      const confirmation = buildDeleteOperationConfirmation([], completed);
      opener.blur();

      confirmation.unmount();

      await waitFor(() => {
        expect(document.activeElement === opener).toBe(focused);
      });
      opener.remove();
    },
  );
});

const repot: Journal.Operation = {
  id: Journal.parseOperationId("o1"),
  plant: Journal.parsePlantId("p1"),
  date: Journal.parseInstant("2026-03-03T00:00:00Z"),
  details: {
    kind: "repot",
    substrate: Journal.makeSubstrate([
      {
        component: Journal.parseSubstrateComponentId("00000000-0000-4000-8000-000000000003"),
        share: Journal.parsePercentage(100),
      },
    ]),
    maybeNote: null,
  },
};

const buildDeleteOperationConfirmation = (calls: string[], completed: boolean) =>
  render(() => (
    <DeleteOperationConfirmation
      operation={repot}
      completed={completed}
      onConfirm={() => Promise.resolve(void calls.push("confirm"))}
      onCancel={() => calls.push("cancel")}
    />
  ));
