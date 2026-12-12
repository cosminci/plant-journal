import * as Testing from "@solidjs/testing-library";
import userEvent from "@testing-library/user-event";
import { createSignal } from "solid-js";
import type { ComponentProps } from "solid-js";
import { afterEach, describe, expect, it, vi } from "vitest";
import { OperationForm } from "../../src/app/OperationForm";
import { initialSubstrateParts } from "../../src/app/SubstrateFields";
import * as Journal from "../../src/domain/Journal";

const perliteId = Journal.parseSubstrateComponentId("00000000-0000-4000-8000-000000000003");
const pineBarkId = Journal.parseSubstrateComponentId("00000000-0000-4000-8000-000000000004");
const substrateComponents: readonly Journal.SubstrateComponent[] = [
  {
    id: perliteId,
    data: {
      name: Journal.parseSubstrateComponentName("Perlite"),
      maybeInfo: Journal.parseSubstrateComponentInfo("Improves drainage.\nUse up to 30%."),
    },
    status: "active",
  },
  {
    id: pineBarkId,
    data: { name: Journal.parseSubstrateComponentName("Pine bark"), maybeInfo: null },
    status: "active",
  },
];
const neemId = Journal.parsePesticideId("00000000-0000-4000-8001-000000000003");
const soapId = Journal.parsePesticideId("00000000-0000-4000-8001-000000000004");
const neem: Journal.Pesticide = {
  id: neemId,
  data: {
    name: Journal.parsePesticideName("Neem oil"),
    type: "insecticide",
    maybeInfo: Journal.parsePesticideInfo("Dilute before use.\nApply weekly."),
  },
  status: "active",
};
const soap: Journal.Pesticide = {
  id: soapId,
  data: {
    name: Journal.parsePesticideName("Insecticidal soap"),
    type: "insecticide",
    maybeInfo: null,
  },
  status: "active",
};
const pesticides: readonly Journal.Pesticide[] = [neem, soap];

const Form = (props: Omit<ComponentProps<typeof OperationForm>, "parts" | "onParts">) => {
  const initial = props.initial;
  const [parts, setParts] = createSignal(
    initial?.kind === "repot"
      ? [...initial.substrate]
      : initialSubstrateParts(props.substrateComponents),
  );
  return <OperationForm {...props} parts={parts()} onParts={setParts} />;
};

afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllEnvs();
});

describe("OperationForm", () => {
  it("should log the default local minute and a keyboard-edited local minute as instants", async () => {
    vi.useFakeTimers();
    const user = userEvent.setup({ advanceTimers: vi.advanceTimersByTime });
    vi.setSystemTime(new Date(2026, 8, 23, 14, 35, 48));
    const submitted: Journal.Instant[] = [];
    Testing.render(() => (
      <Form
        initial={undefined}
        substrateComponents={substrateComponents}
        pesticides={pesticides}
        onAddSubstrateComponent={() => undefined}
        onEditSubstrateComponent={() => undefined}
        onSaveSubstrateMix={() => undefined}
        onLoadSubstrateMix={() => undefined}
        onAddPesticide={() => undefined}
        onEditPesticide={() => undefined}
        onSubmit={(_, date) => {
          submitted.push(date);
          return Promise.resolve();
        }}
        onCancel={() => undefined}
      />
    ));

    const date = Testing.screen.getByLabelText("Date and time");
    expect(date).toHaveAttribute("type", "datetime-local");
    expect(date).toHaveValue("2026-09-23T14:35");
    date.focus();
    await user.click(Testing.screen.getByRole("button", { name: "Save operation" }));
    await Promise.resolve();
    await user.clear(date);
    await user.type(date, "2026-08-14T10:07");
    await user.click(Testing.screen.getByRole("button", { name: "Save operation" }));

    const expectedDates = [
      Journal.parseInstant(new Date(2026, 8, 23, 14, 35).toISOString()),
      Journal.parseInstant(new Date(2026, 7, 14, 10, 7).toISOString()),
    ];
    expect(submitted).toEqual(expectedDates);
  });

  it("should keep missing and invalid operation dates in the form with an accessible error", async () => {
    const user = userEvent.setup();
    const submitted: Journal.Instant[] = [];
    Testing.render(() => (
      <Form
        initial={undefined}
        substrateComponents={substrateComponents}
        pesticides={pesticides}
        onAddSubstrateComponent={() => undefined}
        onEditSubstrateComponent={() => undefined}
        onSaveSubstrateMix={() => undefined}
        onLoadSubstrateMix={() => undefined}
        onAddPesticide={() => undefined}
        onEditPesticide={() => undefined}
        onSubmit={(_, date) => {
          submitted.push(date);
          return Promise.resolve();
        }}
        onCancel={() => undefined}
      />
    ));

    const date = Testing.screen.getByLabelText("Date and time");
    await user.clear(date);
    await user.click(Testing.screen.getByRole("button", { name: "Save operation" }));
    const alert = Testing.screen.getByRole("alert");
    expect(date).toHaveAttribute("aria-invalid", "true");
    expect(date).toHaveAttribute("aria-describedby", alert.id);
    expect(alert).toHaveTextContent("Enter a valid date and time.");
    vi.stubEnv("TZ", "America/New_York");
    await user.type(date, "2026-03-08T02:30");
    expect(date).toHaveValue("2026-03-08T02:30");
    await user.click(Testing.screen.getByRole("button", { name: "Save operation" }));
    expect(Testing.screen.getByRole("alert")).toHaveTextContent("Enter a valid date and time.");
    expect(submitted).toEqual([]);
    expect(Testing.screen.getByRole("form", { name: "Log operation" })).toBeInTheDocument();
  });

  it("should preserve care details, omit None, and allow collapsing", async () => {
    const user = userEvent.setup();
    let cancelled = false;
    Testing.render(() => (
      <Form
        initial={{
          kind: "care",
          actions: new Set(["watered"]),
          pesticides: new Set(),
          moisture: "wet",
          maybeNote: null,
        }}
        substrateComponents={substrateComponents}
        pesticides={pesticides}
        onAddSubstrateComponent={() => undefined}
        onEditSubstrateComponent={() => undefined}
        onSaveSubstrateMix={() => undefined}
        onLoadSubstrateMix={() => undefined}
        onAddPesticide={() => undefined}
        onEditPesticide={() => undefined}
        onSubmit={() => Promise.resolve()}
        onCancel={() => {
          cancelled = true;
        }}
      />
    ));

    expect(Testing.screen.getByRole("heading", { name: "Edit operation" })).toBeInTheDocument();
    expect(Testing.screen.queryByText("Amend entry")).not.toBeInTheDocument();
    expect(
      Testing.screen.queryByText("Record what changed while the details are still fresh."),
    ).not.toBeInTheDocument();
    expect(Testing.screen.getByRole("combobox", { name: "Operation type" })).toBeDisabled();
    expect(Testing.screen.getByRole("combobox", { name: "Moisture" })).toHaveValue("wet");
    expect(Testing.screen.queryByRole("checkbox", { name: "None" })).not.toBeInTheDocument();
    const actionChoices = Testing.within(
      Testing.screen.getByRole("group", { name: "Care actions" }),
    )
      .getAllByRole("checkbox")
      .map((choice) => choice.parentElement?.textContent);
    expect(actionChoices).toEqual(["Watered", "Showered", "Fertilized", "Pruned", "Pesticide"]);
    expect(
      Testing.screen
        .getByRole("combobox", { name: "Moisture" })
        .compareDocumentPosition(Testing.screen.getByRole("group", { name: "Care actions" })) &
        Node.DOCUMENT_POSITION_FOLLOWING,
    ).toBeTruthy();

    const watered = Testing.screen.getByRole("checkbox", { name: "Watered" });
    expect(watered).toBeChecked();
    await user.click(watered);
    expect(watered).not.toBeChecked();
    await user.click(Testing.screen.getByRole("button", { name: "Collapse operation editor" }));
    expect(cancelled).toBe(true);
  });

  const repot: Journal.OperationDetails = {
    kind: "repot",
    substrate: Journal.makeSubstrate([
      { component: perliteId, share: Journal.parsePercentage(100) },
    ]),
    maybeNote: null,
  };

  it("should require distinct substrate components with shares totaling at most 100", async () => {
    const user = userEvent.setup();
    const submitted: Journal.OperationDetails[] = [];
    Testing.render(() => (
      <Form
        initial={repot}
        substrateComponents={substrateComponents}
        pesticides={pesticides}
        onAddSubstrateComponent={() => undefined}
        onEditSubstrateComponent={() => undefined}
        onSaveSubstrateMix={() => undefined}
        onLoadSubstrateMix={() => undefined}
        onAddPesticide={() => undefined}
        onEditPesticide={() => undefined}
        onSubmit={(details) => {
          submitted.push(details);
          return Promise.resolve();
        }}
        onCancel={() => undefined}
      />
    ));

    expect(Testing.screen.getByRole("tooltip", { name: /Improves drainage/ })).toHaveTextContent(
      "Improves drainage. Use up to 30%.",
    );
    const share = Testing.screen.getByRole("spinbutton", { name: "Component 1 share" });
    share.focus();
    await user.clear(share);
    await user.type(share, "0");
    expect(document.activeElement).toBe(share);
    await user.click(Testing.screen.getByRole("button", { name: "Save operation" }));
    expect(Testing.screen.getByRole("alert")).toHaveTextContent(
      "Each substrate share must be a whole number from 1 to 100%.",
    );

    await user.clear(share);
    await user.type(share, "100");
    expect(Testing.screen.queryByText("Component", { exact: true })).not.toBeInTheDocument();
    expect(Testing.screen.queryByText("Share", { exact: true })).not.toBeInTheDocument();
    expect(Testing.screen.getByText("%")).toBeInTheDocument();

    // A row's dropdown reselects the component in place before we commit to the mix.
    const firstComponent = Testing.screen.getByRole("combobox", { name: "Component 1" });
    await user.selectOptions(firstComponent, pineBarkId);
    expect(firstComponent).toHaveValue(pineBarkId);
    await user.selectOptions(firstComponent, perliteId);
    expect(firstComponent).toHaveValue(perliteId);

    await user.click(Testing.screen.getByRole("button", { name: "Extend mix" }));
    const secondComponent = Testing.screen.getByRole("combobox", { name: "Component 2" });
    expect(secondComponent).toHaveValue(pineBarkId);
    // The already-chosen perlite is not offered again, so a duplicate cannot be built:
    // only the row's own pine bark remains selectable.
    expect(Testing.within(secondComponent).getAllByRole("option")).toHaveLength(1);

    // Perlite 100% + pine bark 1% exceeds the total; the disabled Save-mix button
    // now explains why rather than staying silently greyed out.
    expect(Testing.screen.getByRole("button", { name: "Save mix" })).toBeDisabled();
    expect(
      Testing.screen.getByText("Substrate shares cannot total more than 100%."),
    ).toBeInTheDocument();
    await user.click(Testing.screen.getByRole("button", { name: "Save operation" }));
    expect(Testing.screen.getByRole("alert")).toHaveTextContent(
      "Substrate shares cannot total more than 100%.",
    );

    await user.clear(share);
    await user.type(share, "80");
    await user.click(Testing.screen.getByRole("button", { name: "Save operation" }));
    expect(submitted).toEqual([
      {
        kind: "repot",
        substrate: Journal.makeSubstrate([
          { component: perliteId, share: Journal.parsePercentage(80) },
          { component: pineBarkId, share: Journal.parsePercentage(1) },
        ]),
        maybeNote: null,
      },
    ]);
  });

  it("should not extend the substrate mix when every component is already chosen", async () => {
    const user = userEvent.setup();
    Testing.render(() => (
      <Form
        initial={repot}
        substrateComponents={substrateComponents}
        pesticides={pesticides}
        onAddSubstrateComponent={() => undefined}
        onEditSubstrateComponent={() => undefined}
        onSaveSubstrateMix={() => undefined}
        onLoadSubstrateMix={() => undefined}
        onAddPesticide={() => undefined}
        onEditPesticide={() => undefined}
        onSubmit={() => Promise.resolve()}
        onCancel={() => undefined}
      />
    ));

    const extend = Testing.screen.getByRole("button", { name: "Extend mix" });
    await user.click(extend);
    expect(Testing.screen.getByRole("combobox", { name: "Component 2" })).toBeInTheDocument();
    expect(extend).toBeDisabled();

    await user.click(extend);
    expect(Testing.screen.queryByRole("combobox", { name: "Component 3" })).toBeNull();

    // Removing a row frees its component and re-enables extending the mix.
    await user.click(Testing.screen.getByRole("button", { name: "Remove component 2" }));
    expect(Testing.screen.queryByRole("combobox", { name: "Component 2" })).toBeNull();
    expect(extend).toBeEnabled();
  });

  it("should reveal pesticide choices last and clear them when deselected", async () => {
    const user = userEvent.setup();
    const submitted: Journal.OperationDetails[] = [];
    let addRequests = 0;
    const editRequests: Journal.Pesticide[] = [];
    Testing.render(() => (
      <Form
        initial={undefined}
        substrateComponents={substrateComponents}
        pesticides={pesticides}
        onAddSubstrateComponent={() => undefined}
        onEditSubstrateComponent={() => undefined}
        onSaveSubstrateMix={() => undefined}
        onLoadSubstrateMix={() => undefined}
        onAddPesticide={() => {
          addRequests += 1;
        }}
        onEditPesticide={(pesticide) => {
          editRequests.push(pesticide);
        }}
        onSubmit={(details) => {
          submitted.push(details);
          return Promise.resolve();
        }}
        onCancel={() => undefined}
      />
    ));

    expect(Testing.screen.queryByRole("checkbox", { name: "Neem oil" })).not.toBeInTheDocument();
    await user.click(Testing.screen.getByRole("checkbox", { name: "Pesticide" }));
    expect(Testing.screen.getByRole("tooltip", { name: /Dilute before use/ })).toHaveTextContent(
      "Dilute before use. Apply weekly.",
    );
    expect(
      Testing.screen
        .getByRole("combobox", { name: "Moisture" })
        .compareDocumentPosition(Testing.screen.getByRole("checkbox", { name: "Neem oil" })) &
        Node.DOCUMENT_POSITION_FOLLOWING,
    ).toBeTruthy();
    expect(Testing.screen.getAllByLabelText("Insecticide")).toHaveLength(2);
    await user.click(Testing.screen.getByRole("checkbox", { name: "Neem oil" }));
    await user.click(Testing.screen.getByRole("checkbox", { name: "Insecticidal soap" }));
    await user.click(Testing.screen.getByRole("checkbox", { name: "Neem oil" }));
    await user.click(Testing.screen.getByRole("checkbox", { name: "Neem oil" }));
    await user.click(Testing.screen.getByRole("button", { name: "Edit Neem oil" }));
    expect(editRequests).toEqual([pesticides[0]]);
    await user.click(Testing.screen.getByRole("button", { name: "Define new pesticide" }));
    expect(addRequests).toBe(1);
    await user.click(Testing.screen.getByRole("checkbox", { name: "Pesticide" }));
    expect(Testing.screen.queryByRole("checkbox", { name: "Neem oil" })).not.toBeInTheDocument();
    await user.click(Testing.screen.getByRole("checkbox", { name: "Pesticide" }));
    expect(Testing.screen.getByRole("checkbox", { name: "Neem oil" })).not.toBeChecked();
    await user.click(Testing.screen.getByRole("checkbox", { name: "Neem oil" }));
    await user.click(Testing.screen.getByRole("checkbox", { name: "Insecticidal soap" }));
    await user.click(Testing.screen.getByRole("button", { name: "Save operation" }));

    await Testing.waitFor(() => {
      expect(submitted).toEqual([
        {
          kind: "care",
          actions: new Set(["pesticide"]),
          pesticides: new Set([neemId, soapId]),
          moisture: "noReading",
          maybeNote: null,
        },
      ]);
    });
  });

  it("should exclude an archived pesticide from new selection but keep an already-selected one visible", async () => {
    const user = userEvent.setup();
    const archivedPesticides: readonly Journal.Pesticide[] = [
      { ...neem, status: "archived" },
      soap,
    ];
    Testing.render(() => (
      <Form
        initial={{
          kind: "care",
          actions: new Set(["pesticide"]),
          pesticides: new Set([neemId]),
          moisture: "noReading",
          maybeNote: null,
        }}
        substrateComponents={substrateComponents}
        pesticides={archivedPesticides}
        onAddSubstrateComponent={() => undefined}
        onEditSubstrateComponent={() => undefined}
        onAddPesticide={() => undefined}
        onEditPesticide={() => undefined}
        onSaveSubstrateMix={() => undefined}
        onLoadSubstrateMix={() => undefined}
        onSubmit={() => Promise.resolve()}
        onCancel={() => undefined}
      />
    ));

    expect(Testing.screen.getByRole("checkbox", { name: "Neem oil" })).toBeChecked();
    await user.click(Testing.screen.getByRole("checkbox", { name: "Neem oil" }));
    expect(Testing.screen.queryByRole("checkbox", { name: "Neem oil" })).not.toBeInTheDocument();
  });

  it("should treat a persisted None action as no selected action", async () => {
    const user = userEvent.setup();
    const submitted: Journal.OperationDetails[] = [];
    Testing.render(() => (
      <Form
        initial={{
          kind: "care",
          actions: new Set(["noAction"]),
          pesticides: new Set(),
          moisture: "noReading",
          maybeNote: null,
        }}
        substrateComponents={substrateComponents}
        pesticides={pesticides}
        onAddSubstrateComponent={() => undefined}
        onEditSubstrateComponent={() => undefined}
        onSaveSubstrateMix={() => undefined}
        onLoadSubstrateMix={() => undefined}
        onAddPesticide={() => undefined}
        onEditPesticide={() => undefined}
        onSubmit={(details) => {
          submitted.push(details);
          return Promise.resolve();
        }}
        onCancel={() => undefined}
      />
    ));

    await user.click(Testing.screen.getByRole("button", { name: "Save operation" }));
    await Testing.waitFor(() => {
      expect(submitted[0]).toMatchObject({ actions: new Set() });
    });
  });

  it("should open substrate creation and reject a repot with no components", async () => {
    const user = userEvent.setup();
    let addRequests = 0;
    Testing.render(() => (
      <Form
        initial={undefined}
        substrateComponents={[]}
        pesticides={[]}
        onAddSubstrateComponent={() => {
          addRequests += 1;
        }}
        onEditSubstrateComponent={() => undefined}
        onSaveSubstrateMix={() => undefined}
        onLoadSubstrateMix={() => undefined}
        onAddPesticide={() => undefined}
        onEditPesticide={() => undefined}
        onSubmit={() => Promise.resolve()}
        onCancel={() => undefined}
      />
    ));

    await user.selectOptions(
      Testing.screen.getByRole("combobox", { name: "Operation type" }),
      "repot",
    );
    await user.click(Testing.screen.getByRole("button", { name: "Define new component" }));
    expect(addRequests).toBe(1);
    await user.click(Testing.screen.getByRole("button", { name: "Save operation" }));
    expect(Testing.screen.getByRole("alert")).toHaveTextContent(
      "Add at least one substrate component.",
    );
  });

  it("should prevent another save while a save is in progress", async () => {
    const user = userEvent.setup();
    let submissions = 0;
    let finishSaving: () => void = () => undefined;
    const saving = new Promise<void>((resolve) => {
      finishSaving = resolve;
    });
    Testing.render(() => (
      <Form
        initial={undefined}
        substrateComponents={substrateComponents}
        pesticides={pesticides}
        onAddSubstrateComponent={() => undefined}
        onEditSubstrateComponent={() => undefined}
        onSaveSubstrateMix={() => undefined}
        onLoadSubstrateMix={() => undefined}
        onAddPesticide={() => undefined}
        onEditPesticide={() => undefined}
        onSubmit={() => {
          submissions += 1;
          return saving;
        }}
        onCancel={() => undefined}
      />
    ));

    await user.click(Testing.screen.getByRole("button", { name: "Save operation" }));
    const savingButton = Testing.screen.getByRole("button", { name: "Saving…" });
    expect(savingButton).toBeDisabled();
    await user.click(savingButton);
    expect(submissions).toBe(1);

    finishSaving();
    await Testing.waitFor(() => {
      expect(Testing.screen.getByRole("button", { name: "Save operation" })).toBeEnabled();
    });
  });

  it("should show a delete action next to save for an existing operation", async () => {
    // New/unsaved operation: no Delete control
    const user = userEvent.setup();
    Testing.render(() => (
      <Form
        initial={undefined}
        substrateComponents={substrateComponents}
        pesticides={pesticides}
        onAddSubstrateComponent={() => undefined}
        onEditSubstrateComponent={() => undefined}
        onSaveSubstrateMix={() => undefined}
        onLoadSubstrateMix={() => undefined}
        onAddPesticide={() => undefined}
        onEditPesticide={() => undefined}
        onSubmit={() => Promise.resolve()}
        onCancel={() => undefined}
      />
    ));
    expect(Testing.screen.queryByRole("button", { name: "Delete" })).not.toBeInTheDocument();
    Testing.cleanup();

    // Existing operation: Delete control present with correct position and callback
    let deletions = 0;
    Testing.render(() => (
      <Form
        initial={{
          kind: "care",
          actions: new Set(["watered"]),
          pesticides: new Set(),
          moisture: "wet",
          maybeNote: null,
        }}
        substrateComponents={substrateComponents}
        pesticides={pesticides}
        onAddSubstrateComponent={() => undefined}
        onEditSubstrateComponent={() => undefined}
        onSaveSubstrateMix={() => undefined}
        onLoadSubstrateMix={() => undefined}
        onAddPesticide={() => undefined}
        onEditPesticide={() => undefined}
        onSubmit={() => Promise.resolve()}
        onCancel={() => undefined}
        onDelete={{
          controlId: "delete-operation-o1",
          onClick: () => {
            deletions += 1;
          },
        }}
      />
    ));

    const deleteButton = Testing.screen.getByRole("button", { name: "Delete" });
    expect(deleteButton).toHaveAttribute("type", "button");
    expect(deleteButton).toHaveAttribute("id", "delete-operation-o1");
    expect(
      deleteButton.compareDocumentPosition(
        Testing.screen.getByRole("button", { name: "Save operation" }),
      ) & Node.DOCUMENT_POSITION_FOLLOWING,
    ).toBeTruthy();

    await user.click(deleteButton);

    expect(deletions).toBe(1);
  });
});
