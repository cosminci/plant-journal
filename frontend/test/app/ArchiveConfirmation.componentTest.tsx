import { render, screen, waitFor, within } from "@solidjs/testing-library";
import userEvent from "@testing-library/user-event";
import { describe, expect, it } from "vitest";
import { ArchiveConfirmation } from "../../src/app/ArchiveConfirmation";
import { buildArchivePlantControlId, gardenToggleControlId } from "../../src/app/ControlIds";
import * as Journal from "../../src/domain/Journal";

describe("ArchiveConfirmation", () => {
  it.each([
    { control: "Move to cemetery", expected: ["confirm"] },
    { control: "Cancel", expected: ["cancel"] },
  ])("should ask to move the named plant and report $control", async ({ control, expected }) => {
    const user = userEvent.setup();
    const calls: string[] = [];
    buildArchiveConfirmation(calls, false);
    const dialog = screen.getByRole("alertdialog", { name: "Move Fern to cemetery" });

    await user.click(within(dialog).getByRole("button", { name: control }));

    expect(dialog).toHaveTextContent("This moves Fern to the cemetery permanently.");
    expect(calls).toEqual(expected);
  });

  it("should fall back to the garden toggle when the archived plant's control is gone", async () => {
    const gardenToggle = document.body.appendChild(document.createElement("button"));
    gardenToggle.id = gardenToggleControlId;
    const opener = document.body.appendChild(document.createElement("button"));
    opener.id = buildArchivePlantControlId(fern.id);
    opener.focus();

    buildArchiveConfirmation([], true).unmount();
    opener.remove();

    await waitFor(() => {
      expect(gardenToggle).toHaveFocus();
    });
    gardenToggle.remove();
  });
});

const fern: Journal.Plant = {
  id: Journal.parsePlantId("p1"),
  registeredAt: Journal.parseInstant("2026-02-01T00:00:00Z"),
  details: {
    species: Journal.parseSpecies("Ficus lyrata"),
    maybeNickname: Journal.parseNickname("Fern"),
    location: Journal.parseLocation("Balcony"),
    substrate: Journal.makeSubstrate([
      {
        component: Journal.parseSubstrateComponentId("00000000-0000-4000-8000-000000000003"),
        share: Journal.parsePercentage(100),
      },
    ]),
    status: "active",
  },
};

const buildArchiveConfirmation = (calls: string[], completed: boolean) =>
  render(() => (
    <ArchiveConfirmation
      plant={fern}
      completed={completed}
      onConfirm={() => Promise.resolve(void calls.push("confirm"))}
      onCancel={() => calls.push("cancel")}
    />
  ));
