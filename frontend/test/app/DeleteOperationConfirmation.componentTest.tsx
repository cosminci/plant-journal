import { render, screen, waitFor, within } from "@solidjs/testing-library";
import { describe, expect, it } from "vitest";
import { DeleteOperationConfirmation } from "../../src/app/DeleteOperationConfirmation";
import * as Journal from "../../src/domain/Journal";

describe("delete operation confirmation", () => {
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

  it("should label the dialog and buttons for deleting the named operation", () => {
    render(() => (
      <DeleteOperationConfirmation
        operation={repot}
        completed={false}
        onConfirm={() => Promise.resolve(undefined)}
        onCancel={() => undefined}
      />
    ));
    const dialog = screen.getByRole("alertdialog", {
      name: "Delete this Repot operation from 03.03.2026",
    });
    expect(within(dialog).getByRole("button", { name: "Delete permanently" })).toBeInTheDocument();
    expect(
      within(dialog).getByText(/removes the operation from the plant's history permanently/),
    ).toBeInTheDocument();
  });

  it("should restore focus to the operation's delete control on cancel, but not once completed", async () => {
    const opener = document.createElement("button");
    opener.id = "delete-operation-o1";
    document.body.appendChild(opener);

    const cancelled = render(() => (
      <DeleteOperationConfirmation
        operation={repot}
        completed={false}
        onConfirm={() => Promise.resolve(undefined)}
        onCancel={() => undefined}
      />
    ));
    cancelled.unmount();
    await waitFor(() => {
      expect(opener).toHaveFocus();
    });

    opener.blur();
    const completed = render(() => (
      <DeleteOperationConfirmation
        operation={repot}
        completed={true}
        onConfirm={() => Promise.resolve(undefined)}
        onCancel={() => undefined}
      />
    ));
    completed.unmount();

    expect(opener).not.toHaveFocus();
    opener.remove();
  });
});
