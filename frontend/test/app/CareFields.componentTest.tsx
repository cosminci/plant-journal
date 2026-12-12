import { render, screen, within } from "@solidjs/testing-library";
import userEvent from "@testing-library/user-event";
import { describe, expect, it } from "vitest";
import { CareFields } from "../../src/app/CareFields";
import * as Journal from "../../src/domain/Journal";

describe("CareFields", () => {
  it("should report the moisture reading and care actions chosen", async () => {
    const user = userEvent.setup();
    const calls: unknown[][] = [];
    buildCareFields(calls, new Set(["watered"]), [], new Set());
    const moisture = screen.getByRole("combobox", { name: "Moisture" });

    await user.selectOptions(moisture, "dry");
    await user.click(screen.getByRole("checkbox", { name: "Watered" }));
    await user.click(screen.getByRole("checkbox", { name: "Pruned" }));

    expect(calls).toEqual([
      ["moisture", "dry"],
      ["action", "watered", false],
      ["action", "pruned", true],
    ]);
    expect(
      screen.getAllByRole("checkbox").map((choice) => choice.parentElement?.textContent),
    ).toEqual(["Watered", "Showered", "Fertilized", "Pruned", "Pesticide"]);
    expect(screen.queryByRole("group", { name: "Pesticides" })).not.toBeInTheDocument();
  });

  it("should offer active and already chosen pesticides once the pesticide action is chosen", async () => {
    const user = userEvent.setup();
    const calls: unknown[][] = [];
    const neem = buildPesticide("1", "Neem oil", "archived", "Dilute before use.\nApply weekly.");
    const soap = buildPesticide("2", "Insecticidal soap", "active", null);
    const sulfur = buildPesticide("3", "Sulfur", "archived", null);
    buildCareFields(calls, new Set(["pesticide"]), [neem, soap, sulfur], new Set([neem.id]));
    const pesticides = screen.getByRole("group", { name: "Pesticides" });
    const choices = within(pesticides).getAllByRole<HTMLInputElement>("checkbox");
    const shown = choices.map((choice) => [choice.parentElement?.textContent, choice.checked]);

    await user.click(screen.getByRole("checkbox", { name: "Insecticidal soap" }));
    await user.click(screen.getByRole("checkbox", { name: "Neem oil" }));
    await user.click(screen.getByRole("button", { name: "Edit Neem oil" }));
    await user.click(screen.getByRole("button", { name: "Define new pesticide" }));

    expect(calls).toEqual([
      ["pesticide", soap.id, true],
      ["pesticide", neem.id, false],
      ["editPesticide", neem],
      ["addPesticide"],
    ]);
    expect(shown).toEqual([
      ["Neem oil", true],
      ["Insecticidal soap", false],
    ]);
    expect(within(pesticides).getAllByRole("img", { name: "Insecticide" })).toHaveLength(2);
    expect(screen.getByRole("tooltip", { name: /Dilute before use/ })).toHaveTextContent(
      "Dilute before use. Apply weekly.",
    );
  });
});

const buildPesticide = (
  id: string,
  name: string,
  status: Journal.PesticideStatus,
  info: string | null,
) =>
  ({
    id: Journal.parsePesticideId(`00000000-0000-4000-8001-00000000000${id}`),
    data: {
      name: Journal.parsePesticideName(name),
      type: "insecticide",
      maybeInfo: info === null ? null : Journal.parsePesticideInfo(info),
    },
    status,
  }) satisfies Journal.Pesticide;

const buildCareFields = (
  calls: unknown[][],
  actions: ReadonlySet<Journal.ActionType>,
  pesticides: readonly Journal.Pesticide[],
  selectedPesticides: ReadonlySet<Journal.PesticideId>,
) =>
  render(() => (
    <CareFields
      actions={actions}
      moisture="noReading"
      pesticides={pesticides}
      selectedPesticides={selectedPesticides}
      onActionChange={(action, checked) => calls.push(["action", action, checked])}
      onMoistureChange={(moisture) => calls.push(["moisture", moisture])}
      onPesticideChange={(pesticide, checked) => calls.push(["pesticide", pesticide, checked])}
      onAddPesticide={() => calls.push(["addPesticide"])}
      onEditPesticide={(pesticide) => calls.push(["editPesticide", pesticide])}
    />
  ));
