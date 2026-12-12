import { render, screen, waitFor, within } from "@solidjs/testing-library";
import { describe, expect, it } from "vitest";
import { ArchiveConfirmation } from "../../src/app/ArchiveConfirmation";
import { buildArchivePlantControlId, gardenToggleControlId } from "../../src/app/ControlIds";
import * as Journal from "../../src/domain/Journal";

describe("archive confirmation", () => {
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
  it("should label the dialog and buttons for moving the named plant to the cemetery", () => {
    render(() => (
      <ArchiveConfirmation
        plant={fern}
        completed={false}
        onConfirm={() => Promise.resolve(undefined)}
        onCancel={() => undefined}
      />
    ));
    const dialog = screen.getByRole("alertdialog", { name: "Move Fern to cemetery" });
    expect(within(dialog).getByRole("button", { name: "Move to cemetery" })).toBeInTheDocument();
    expect(within(dialog).getByText(/moves Fern to the cemetery permanently/)).toBeInTheDocument();
  });

  it("should fall back to the garden toggle when the archived plant's control is gone", async () => {
    const gardenToggle = document.createElement("button");
    gardenToggle.id = gardenToggleControlId;
    document.body.appendChild(gardenToggle);
    const opener = document.createElement("button");
    opener.id = buildArchivePlantControlId(fern.id);
    document.body.appendChild(opener);
    opener.focus();

    const { unmount } = render(() => (
      <ArchiveConfirmation
        plant={fern}
        completed={true}
        onConfirm={() => Promise.resolve(undefined)}
        onCancel={() => undefined}
      />
    ));
    unmount();

    await waitFor(() => {
      expect(gardenToggle).toHaveFocus();
    });
    gardenToggle.remove();
    opener.remove();
  });
});
