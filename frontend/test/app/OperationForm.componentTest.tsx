import { render, screen } from "@solidjs/testing-library";
import userEvent from "@testing-library/user-event";
import { createSignal } from "solid-js";
import { afterEach, describe, expect, it, vi } from "vitest";
import { OperationForm } from "../../src/app/OperationForm";
import { initialSubstrateParts } from "../../src/app/SubstrateFields";
import * as Journal from "../../src/domain/Journal";

afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllEnvs();
});

describe("OperationForm", () => {
  it("should log the chosen care details at the current local minute", async () => {
    const user = userEvent.setup();
    const calls: unknown[][] = [];
    buildOperationForm(calls, { now: new Date(2026, 8, 23, 14, 35, 48) });

    await user.selectOptions(screen.getByRole("combobox", { name: "Moisture" }), "dry");
    await user.click(screen.getByRole("checkbox", { name: "Watered" }));
    await user.click(screen.getByRole("checkbox", { name: "Pesticide" }));
    await user.click(screen.getByRole("checkbox", { name: "Neem oil" }));
    await user.type(screen.getByRole("textbox", { name: "Notes" }), "  Misted leaves  ");
    await user.click(screen.getByRole("button", { name: "Save operation" }));

    expect(calls).toEqual([
      [
        "submit",
        {
          kind: "care",
          actions: new Set(["watered", "pesticide"]),
          pesticides: new Set([neem.id]),
          moisture: "dry",
          maybeNote: "Misted leaves",
        },
        new Date(2026, 8, 23, 14, 35).toISOString(),
      ],
    ]);
    expect(screen.getByRole("form", { name: "Log operation" })).toBeInTheDocument();
    expect(screen.getByLabelText("Date and time")).toHaveValue("2026-09-23T14:35");
    expect(screen.getByRole("button", { name: "Save operation" })).toBeEnabled();
    expect(screen.queryByRole("button", { name: "Delete" })).not.toBeInTheDocument();
  });

  it("should log a repot with the substrate mix as edited", async () => {
    const user = userEvent.setup();
    const calls: unknown[][] = [];
    buildOperationForm(calls, { now: new Date(2026, 8, 23, 14, 35) });
    const substrate = Journal.makeSubstrate([
      { component: perlite.id, share: Journal.parsePercentage(80) },
      { component: bark.id, share: Journal.parsePercentage(1) },
    ]);

    await user.selectOptions(screen.getByRole("combobox", { name: "Operation type" }), "repot");
    await user.clear(screen.getByRole("spinbutton", { name: "Component 1 share" }));
    await user.type(screen.getByRole("spinbutton", { name: "Component 1 share" }), "80");
    await user.click(screen.getByRole("button", { name: "Extend mix" }));
    await user.click(screen.getByRole("button", { name: "Save mix" }));
    await user.click(screen.getByRole("button", { name: "Save operation" }));

    expect(calls).toEqual([
      ["saveMix", substrate],
      [
        "submit",
        { kind: "repot", substrate, maybeNote: null },
        new Date(2026, 8, 23, 14, 35).toISOString(),
      ],
    ]);
  });

  it("should save an edited operation without offering its date or type", async () => {
    const user = userEvent.setup();
    const calls: unknown[][] = [];
    const initial: Journal.OperationDetails = {
      kind: "care",
      actions: new Set(["noAction"]),
      pesticides: new Set(),
      moisture: "wet",
      maybeNote: Journal.parseNote("Misted"),
    };
    buildOperationForm(calls, { initial, now: new Date(2026, 8, 23, 14, 35) });

    await user.click(screen.getByRole("button", { name: "Save operation" }));

    expect(calls).toEqual([
      ["submit", { ...initial, actions: new Set() }, new Date(2026, 8, 23, 14, 35).toISOString()],
    ]);
    expect(screen.getByRole("form", { name: "Edit operation" })).toBeInTheDocument();
    expect(screen.queryByLabelText("Date and time")).not.toBeInTheDocument();
    expect(screen.getByRole("combobox", { name: "Operation type" })).toBeDisabled();
    expect(screen.getByRole("combobox", { name: "Operation type" })).toHaveAccessibleDescription(
      "The type of a saved operation cannot be changed.",
    );
  });

  it.each([
    { control: "Delete", expected: [["delete"]] },
    { control: "Collapse operation editor", expected: [["cancel"]] },
  ])("should report $control without saving", async ({ control, expected }) => {
    const user = userEvent.setup();
    const calls: unknown[][] = [];
    buildOperationForm(calls, { initial: repot, deleteControlId: "delete-operation-o1" });

    await user.click(screen.getByRole("button", { name: control }));

    expect(calls).toEqual(expected);
    expect(screen.getByRole("button", { name: "Delete" })).toHaveAttribute(
      "id",
      "delete-operation-o1",
    );
  });

  it.each([
    {
      cleared: "the pesticide action",
      clicks: ["Pesticide", "Neem oil", "Pesticide", "Pesticide"],
    },
    { cleared: "the chosen pesticide", clicks: ["Pesticide", "Neem oil", "Neem oil"] },
  ])("should log no pesticides when $cleared is cleared", async (row) => {
    const user = userEvent.setup();
    const calls: unknown[][] = [];
    buildOperationForm(calls, { now: new Date(2026, 8, 23, 14, 35) });

    for (const name of row.clicks) await user.click(screen.getByRole("checkbox", { name }));
    await user.click(screen.getByRole("button", { name: "Save operation" }));

    expect(calls).toEqual([
      [
        "submit",
        {
          kind: "care",
          actions: new Set(["pesticide"]),
          pesticides: new Set(),
          moisture: "noReading",
          maybeNote: null,
        },
        new Date(2026, 8, 23, 14, 35).toISOString(),
      ],
    ]);
  });

  it.each([
    { timeZone: "UTC", typed: "2026-02-30T10:00" },
    { timeZone: "America/New_York", typed: "2026-03-08T02:30" },
  ])(
    "should keep the nonexistent local time $typed in $timeZone in the form",
    async ({ timeZone, typed }) => {
      const user = userEvent.setup();
      const calls: unknown[][] = [];
      vi.stubEnv("TZ", timeZone);
      buildOperationForm(calls, {});
      const date = screen.getByLabelText("Date and time");

      await user.clear(date);
      await user.type(date, typed);
      await user.click(screen.getByRole("button", { name: "Save operation" }));

      expect(calls).toEqual([]);
      expect(date).toHaveAttribute("aria-invalid", "true");
      expect(date).toHaveAccessibleDescription("Enter a valid date and time.");
    },
  );

  it("should reject a repot without substrate components", async () => {
    const user = userEvent.setup();
    const calls: unknown[][] = [];
    buildOperationForm(calls, { components: [] });

    await user.selectOptions(screen.getByRole("combobox", { name: "Operation type" }), "repot");
    await user.click(screen.getByRole("button", { name: "Save operation" }));

    expect(calls).toEqual([]);
    expect(screen.getByRole("alert")).toHaveTextContent("Add at least one substrate component.");
  });

  it("should block saving and deleting until the save finishes", async () => {
    const user = userEvent.setup();
    const calls: unknown[][] = [];
    buildOperationForm(calls, {
      initial: repot,
      deleteControlId: "delete-operation-o1",
      saved: new Promise(() => undefined),
    });

    await user.click(screen.getByRole("button", { name: "Save operation" }));
    await user.click(screen.getByRole("button", { name: "Saving…" }));

    expect(calls).toHaveLength(1);
    expect(screen.getByRole("button", { name: "Saving…" })).toBeDisabled();
    expect(screen.getByRole("button", { name: "Delete" })).toBeDisabled();
  });
});

const perlite: Journal.SubstrateComponent = {
  id: Journal.parseSubstrateComponentId("00000000-0000-4000-8000-000000000003"),
  data: { name: Journal.parseSubstrateComponentName("Perlite"), maybeInfo: null },
  status: "active",
};
const bark: Journal.SubstrateComponent = {
  id: Journal.parseSubstrateComponentId("00000000-0000-4000-8000-000000000004"),
  data: { name: Journal.parseSubstrateComponentName("Pine bark"), maybeInfo: null },
  status: "active",
};
const neem: Journal.Pesticide = {
  id: Journal.parsePesticideId("00000000-0000-4000-8001-000000000003"),
  data: { name: Journal.parsePesticideName("Neem oil"), type: "insecticide", maybeInfo: null },
  status: "active",
};
const repot: Journal.OperationDetails = {
  kind: "repot",
  substrate: Journal.makeSubstrate([
    { component: perlite.id, share: Journal.parsePercentage(100) },
  ]),
  maybeNote: null,
};

interface Scenario {
  readonly initial: Journal.OperationDetails;
  readonly components: readonly Journal.SubstrateComponent[];
  readonly now: Date;
  readonly saved: Promise<void>;
  readonly deleteControlId: string;
}

const buildOperationForm = (calls: unknown[][], scenario: Partial<Scenario>) => {
  vi.useFakeTimers({ toFake: ["Date"] });
  vi.setSystemTime(scenario.now ?? new Date(2026, 0, 1));
  const components = scenario.components ?? [perlite, bark];
  const [parts, setParts] = createSignal(
    scenario.initial?.kind === "repot"
      ? [...scenario.initial.substrate]
      : initialSubstrateParts(components),
  );
  const deleteAction =
    scenario.deleteControlId === undefined
      ? undefined
      : { controlId: scenario.deleteControlId, onClick: () => calls.push(["delete"]) };
  return render(() => (
    <OperationForm
      initial={scenario.initial}
      substrateComponents={components}
      pesticides={[neem]}
      parts={parts()}
      onParts={setParts}
      onSubmit={(details, date) => {
        calls.push(["submit", details, date]);
        return scenario.saved ?? Promise.resolve();
      }}
      onAddSubstrateComponent={() => undefined}
      onEditSubstrateComponent={() => undefined}
      onSaveSubstrateMix={(substrate) => calls.push(["saveMix", substrate])}
      onLoadSubstrateMix={() => undefined}
      onAddPesticide={() => undefined}
      onEditPesticide={() => undefined}
      onCancel={() => calls.push(["cancel"])}
      onDelete={deleteAction}
    />
  ));
};
