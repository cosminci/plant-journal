import * as Testing from "@solidjs/testing-library";
import userEvent, { type UserEvent } from "@testing-library/user-event";
import { createSignal } from "solid-js";
import type { Accessor } from "solid-js";
import { afterEach, describe, expect, it, vi } from "vitest";
import { OperationSheet } from "../../src/app/OperationSheet";
import * as Journal from "../../src/domain/Journal";
import type { OperationTarget } from "../../src/usecases/JournalEditor";

describe("OperationSheet", () => {
  afterEach(() => vi.useRealTimers());

  const perlite: Journal.SubstrateComponent = {
    id: Journal.parseSubstrateComponentId("00000000-0000-4000-8000-000000000003"),
    data: { name: Journal.parseSubstrateComponentName("Perlite"), maybeInfo: null },
    status: "active",
  };
  const bark: Journal.SubstrateComponent = {
    id: Journal.parseSubstrateComponentId("00000000-0000-4000-8000-000000000004"),
    data: { name: Journal.parseSubstrateComponentName("Bark"), maybeInfo: null },
    status: "active",
  };
  const half = Journal.parsePercentage(50);
  const pumiceMix: Journal.SubstrateMix = {
    id: Journal.parseSubstrateMixId("00000000-0000-4000-8002-000000000001"),
    name: Journal.parseSubstrateMixName("Airy"),
    maybeNotes: null,
    substrate: Journal.makeSubstrate([
      { component: perlite.id, share: Journal.parsePercentage(100) },
    ]),
  };
  const chunkyMix: Journal.SubstrateMix = {
    id: Journal.parseSubstrateMixId("00000000-0000-4000-8002-000000000002"),
    name: Journal.parseSubstrateMixName("Chunky"),
    maybeNotes: null,
    substrate: Journal.makeSubstrate([
      { component: perlite.id, share: half },
      { component: bark.id, share: half },
    ]),
  };

  it("should edit a repot from its saved substrate and submit a loaded mix in its place", async () => {
    vi.useFakeTimers({ toFake: ["Date"] });
    vi.setSystemTime("2026-03-02T09:30:00Z");
    const user = userEvent.setup();
    const calls: SheetCalls = { recorded: [] };
    const repot: Journal.Operation = {
      id: Journal.parseOperationId("00000000-0000-4000-8003-000000000001"),
      plant: Journal.parsePlantId("p1"),
      date: Journal.parseInstant("2026-03-01T10:00:00Z"),
      details: { kind: "repot", substrate: chunkyMix.substrate, maybeNote: null },
    };
    buildOperationSheet(calls, {
      target: { kind: "edit", operation: repot },
      substrateComponents: [perlite, bark],
      substrateMixes: [pumiceMix],
    });
    const savedParts = Testing.screen.getAllByRole("combobox", { name: /^Component \d$/ }).length;
    await user.click(Testing.screen.getByRole("button", { name: "Load saved mix" }));
    const loader = Testing.screen.getByRole("dialog", { name: "Load substrate mix" });
    await user.click(Testing.within(loader).getByRole("button", { name: "Delete Airy" }));

    await user.click(Testing.within(loader).getByRole("button", { name: "Load" }));
    await Testing.waitFor(() => {
      expect(loader).not.toBeInTheDocument();
    });
    await user.click(Testing.screen.getByRole("button", { name: "Save operation" }));

    expect(savedParts).toBe(2);
    expect(calls.recorded).toEqual([
      ["requestDeleteSubstrateMix", pumiceMix],
      [
        "submit",
        { kind: "repot", substrate: pumiceMix.substrate, maybeNote: null },
        Journal.parseInstant("2026-03-02T09:30:00.000Z"),
      ],
    ]);
  });

  it("should save the current substrate as a named mix", async () => {
    const user = userEvent.setup();
    const calls: SheetCalls = { recorded: [] };
    buildOperationSheet(calls, {
      substrateComponents: [perlite],
      addSubstrateMix: () => Promise.resolve({ kind: "added", entry: pumiceMix }),
    });
    await user.selectOptions(
      Testing.screen.getByRole("combobox", { name: "Operation type" }),
      "repot",
    );
    await user.click(Testing.screen.getByRole("button", { name: "Save mix" }));
    const sheet = Testing.screen.getByRole("dialog", { name: "Save substrate mix" });
    await user.type(Testing.within(sheet).getByRole("textbox", { name: "Name" }), "Airy");

    await user.click(Testing.within(sheet).getByRole("button", { name: "Save" }));

    await Testing.waitFor(() => {
      expect(sheet).not.toBeInTheDocument();
    });
    expect(calls.recorded).toEqual([
      ["addSubstrateMix", pumiceMix.name, null, pumiceMix.substrate],
    ]);
  });

  const neem: Journal.Pesticide = {
    id: Journal.parsePesticideId("00000000-0000-4000-8001-000000000003"),
    data: { name: Journal.parsePesticideName("Neem oil"), type: "insecticide", maybeInfo: null },
    status: "active",
  };
  const showRepot = (user: UserEvent) =>
    user.selectOptions(Testing.screen.getByRole("combobox", { name: "Operation type" }), "repot");
  const showPesticides = (user: UserEvent) =>
    user.click(Testing.screen.getByRole("checkbox", { name: "Pesticide" }));

  it.each([
    {
      reveal: showRepot,
      opener: "Define new component",
      editor: "Substrate component editor",
      saved: { kind: "added", entry: bark },
      expected: ["addSubstrateComponent", { name: "Bark", maybeInfo: null }],
    },
    {
      reveal: showRepot,
      opener: "Edit Perlite",
      editor: "Substrate component editor",
      saved: { kind: "edited", entry: bark },
      expected: ["editSubstrateComponent", perlite.id, { name: "Bark", maybeInfo: null }],
    },
    {
      reveal: showPesticides,
      opener: "Edit Neem oil",
      editor: "Pesticide editor",
      saved: { kind: "edited", entry: neem },
      expected: ["editPesticide", neem.id, { name: "Bark", type: "insecticide", maybeInfo: null }],
    },
  ])("should save from the $editor opened by $opener and return to the operation", async (row) => {
    const user = userEvent.setup();
    const calls: SheetCalls = { recorded: [] };
    buildOperationSheet(calls, {
      substrateComponents: [perlite],
      pesticides: [neem],
      saved: row.saved,
    });
    await row.reveal(user);
    await user.click(Testing.screen.getByRole("button", { name: row.opener }));
    const editor = Testing.screen.getByRole("dialog", { name: row.editor });
    const name = Testing.within(editor).getByRole("textbox", { name: "Name" });
    await user.clear(name);
    await user.type(name, "Bark");

    await user.click(Testing.within(editor).getByRole("button", { name: "Save" }));

    await Testing.waitFor(() => {
      expect(editor).not.toBeInTheDocument();
    });
    expect(calls.recorded).toEqual([row.expected]);
  });

  it.each([
    {
      reveal: showRepot,
      opener: "Edit Perlite",
      editor: "Substrate component editor",
      archived: { kind: "archived", entry: { ...perlite, status: "archived" } },
      expected: ["archiveSubstrateComponent", perlite.id],
    },
    {
      reveal: showPesticides,
      opener: "Edit Neem oil",
      editor: "Pesticide editor",
      archived: { kind: "archived", entry: { ...neem, status: "archived" } },
      expected: ["archivePesticide", neem.id],
    },
  ])("should close the $editor once its entry is archived", async (row) => {
    const user = userEvent.setup();
    const calls: SheetCalls = { recorded: [] };
    buildOperationSheet(calls, {
      substrateComponents: [perlite],
      pesticides: [neem],
      archive: () => Promise.resolve(row.archived),
    });
    const operation = Testing.screen.getByRole("dialog", { name: "Operation editor" });
    await row.reveal(user);
    await user.click(Testing.screen.getByRole("button", { name: row.opener }));
    await user.click(Testing.screen.getByRole("button", { name: "Archive" }));
    const inertWhileConfirming = operation.inert;

    await user.click(Testing.screen.getByRole("button", { name: "Archive permanently" }));

    await Testing.waitFor(() => {
      expect(Testing.screen.queryByRole("dialog", { name: row.editor })).toBeNull();
    });
    expect(inertWhileConfirming).toBe(true);
    expect(Testing.screen.queryByRole("alertdialog")).toBeNull();
    expect(operation).toHaveProperty("inert", false);
    expect(calls.recorded).toEqual([row.expected]);
  });

  it.each([
    {
      reveal: showRepot,
      opener: "Edit Perlite",
      editor: "Substrate component editor",
      archive: () =>
        Promise.resolve({ kind: "archiveFailed", reason: new Error("private details") }),
      message: "The substrate component could not be archived.",
    },
    {
      reveal: showRepot,
      opener: "Edit Perlite",
      editor: "Substrate component editor",
      archive: () => Promise.reject(new Error("private details")),
      message: "The substrate component could not be archived.",
    },
    {
      reveal: showPesticides,
      opener: "Edit Neem oil",
      editor: "Pesticide editor",
      archive: () => Promise.resolve({ kind: "alreadyArchived" }),
      message: "This pesticide was already archived.",
    },
    {
      reveal: showPesticides,
      opener: "Edit Neem oil",
      editor: "Pesticide editor",
      archive: () => Promise.reject(new Error("private details")),
      message: "The pesticide could not be archived.",
    },
  ])(
    "should explain a failed archive in the $editor without its reason and keep it open",
    async (row) => {
      const user = userEvent.setup();
      const calls: SheetCalls = { recorded: [] };
      buildOperationSheet(calls, {
        substrateComponents: [perlite],
        pesticides: [neem],
        archive: row.archive,
      });
      await row.reveal(user);
      await user.click(Testing.screen.getByRole("button", { name: row.opener }));
      await user.click(Testing.screen.getByRole("button", { name: "Archive" }));

      await user.click(Testing.screen.getByRole("button", { name: "Archive permanently" }));

      expect(await Testing.screen.findByRole("alert")).toHaveTextContent(row.message);
      expect(Testing.screen.queryByText("private details")).toBeNull();
      expect(Testing.screen.getByRole("dialog", { name: row.editor })).toBeInTheDocument();
    },
  );

  it("should show the caller's save error", () => {
    const calls: SheetCalls = { recorded: [] };

    buildOperationSheet(calls, { saveError: "The operation could not be saved." });

    expect(Testing.screen.getByRole("alert")).toHaveTextContent(
      "The operation could not be saved.",
    );
  });

  it("should ask the caller to close from the collapse control", async () => {
    const user = userEvent.setup();
    const calls: SheetCalls = { recorded: [] };
    buildOperationSheet(calls, {});

    await user.click(Testing.screen.getByRole("button", { name: "Collapse operation editor" }));

    await Testing.waitFor(() => {
      expect(calls.recorded).toEqual([["cancel"]]);
    });
  });

  it("should collapse the load-mix sheet without changing the substrate", async () => {
    const user = userEvent.setup();
    const calls: SheetCalls = { recorded: [] };
    buildOperationSheet(calls, {
      substrateComponents: [perlite, bark],
      substrateMixes: [chunkyMix],
    });
    await showRepot(user);
    await user.click(Testing.screen.getByRole("button", { name: "Load saved mix" }));
    const loader = Testing.screen.getByRole("dialog", { name: "Load substrate mix" });

    await user.click(
      Testing.within(loader).getByRole("button", { name: "Collapse load mix editor" }),
    );

    await Testing.waitFor(() => {
      expect(loader).not.toBeInTheDocument();
    });
    expect(Testing.screen.getAllByRole("combobox", { name: /^Component \d$/ })).toHaveLength(1);
    expect(calls.recorded).toEqual([]);
  });

  it("should trap Tab in the operation editor, close it on Escape, and return focus to its opener", async () => {
    const user = userEvent.setup();
    const calls: SheetCalls = { recorded: [] };
    Testing.render(() => <button id="log-operation-p1">Log operation for Fern</button>);
    const opener = Testing.screen.getByRole("button", { name: "Log operation for Fern" });
    const { unmount } = buildOperationSheet(calls, {});
    const operation = Testing.screen.getByRole("dialog", { name: "Operation editor" });
    const fields = Testing.within(operation);
    const focusOnOpen = document.activeElement;

    await user.tab({ shift: true });
    const focusAfterShiftTab = document.activeElement;
    await user.tab();
    const focusAfterWrappingTab = document.activeElement;
    await user.tab();
    const focusAfterTab = document.activeElement;
    await user.keyboard("{Escape}");
    await Testing.waitFor(() => {
      expect(calls.recorded).toEqual([["cancel"]]);
    });
    const inertWhileClosing = operation.inert;
    unmount();

    expect(focusOnOpen).toBe(operation);
    expect(focusAfterShiftTab).toBe(fields.getByRole("button", { name: "Save operation" }));
    expect(focusAfterWrappingTab).toBe(
      fields.getByRole("button", { name: "Collapse operation editor" }),
    );
    expect(focusAfterTab).toBe(fields.getByLabelText("Date and time"));
    expect(inertWhileClosing).toBe(true);
    expect(opener).toHaveFocus();
  });

  it("should dismiss one layer per Escape: archive confirmation, pesticide editor, then the operation editor", async () => {
    const user = userEvent.setup();
    const calls: SheetCalls = { recorded: [] };
    buildOperationSheet(calls, { pesticides: [neem] });
    await user.click(Testing.screen.getByRole("checkbox", { name: "Pesticide" }));
    const opener = Testing.screen.getByRole("button", { name: "Edit Neem oil" });
    await user.click(opener);
    const editor = Testing.screen.getByRole("dialog", { name: "Pesticide editor" });
    await user.click(Testing.within(editor).getByRole("button", { name: "Archive" }));

    await user.keyboard("{Escape}");
    const editorAfterFirstEscape = Testing.screen.queryByRole("dialog", {
      name: "Pesticide editor",
    });
    const confirmationAfterFirstEscape = Testing.screen.queryByRole("alertdialog");
    await user.keyboard("{Escape}");
    await Testing.waitFor(() => {
      expect(editor).not.toBeInTheDocument();
    });
    await Testing.waitFor(() => {
      expect(opener).toHaveFocus();
    });
    const callsAfterSecondEscape = [...calls.recorded];
    await user.keyboard("{Escape}");

    expect(confirmationAfterFirstEscape).toBeNull();
    expect(editorAfterFirstEscape).toBe(editor);
    expect(callsAfterSecondEscape).toEqual([]);
    await Testing.waitFor(() => {
      expect(calls.recorded).toEqual([["cancel"]]);
    });
  });

  it("should cancel archiving a substrate component without writing and return focus to its archive control", async () => {
    const user = userEvent.setup();
    const calls: SheetCalls = { recorded: [] };
    buildOperationSheet(calls, { substrateComponents: [perlite] });
    await user.selectOptions(
      Testing.screen.getByRole("combobox", { name: "Operation type" }),
      "repot",
    );
    await user.click(Testing.screen.getByRole("button", { name: "Edit Perlite" }));
    const archiveControl = Testing.screen.getByRole("button", { name: "Archive" });
    await user.click(archiveControl);

    await user.click(
      Testing.within(Testing.screen.getByRole("alertdialog")).getByRole("button", {
        name: "Cancel",
      }),
    );

    await Testing.waitFor(() => {
      expect(archiveControl).toHaveFocus();
    });
    expect(Testing.screen.queryByRole("alertdialog")).toBeNull();
    expect(
      Testing.screen.getByRole("dialog", { name: "Substrate component editor" }),
    ).toHaveAttribute("aria-modal", "true");
    expect(calls.recorded).toEqual([]);
  });

  it("should keep the operation editor inert and open on Escape while the caller's delete confirmation shows", async () => {
    const user = userEvent.setup();
    const calls: SheetCalls = { recorded: [] };
    const [deleteConfirming, setDeleteConfirming] = createSignal(true);
    buildOperationSheet(calls, { deleteConfirming });
    const operation = Testing.screen.getByRole("dialog", { name: "Operation editor" });
    const inertWhileConfirming = operation.inert;
    const modalWhileConfirming = operation.getAttribute("aria-modal");

    await user.keyboard("{Escape}");
    setDeleteConfirming(false);

    expect(inertWhileConfirming).toBe(true);
    expect(modalWhileConfirming).toBeNull();
    expect(Testing.screen.getByRole("dialog", { name: "Operation editor" })).toBe(operation);
    expect(operation).toHaveProperty("inert", false);
    expect(operation).toHaveAttribute("aria-modal", "true");
    expect(calls.recorded).toEqual([]);
  });

  it("should keep the operation editor open when a collapsed pesticide editor's save finishes later", async () => {
    const user = userEvent.setup();
    const calls: SheetCalls = { recorded: [] };
    let finishSave!: (result: Journal.CatalogAddResult<Journal.Pesticide>) => void;
    const save = new Promise<Journal.CatalogAddResult<Journal.Pesticide>>((resolve) => {
      finishSave = resolve;
    });
    buildOperationSheet(calls, { addPesticide: () => save });
    const operation = Testing.screen.getByRole("dialog", { name: "Operation editor" });
    await user.click(Testing.screen.getByRole("checkbox", { name: "Pesticide" }));
    await user.click(Testing.screen.getByRole("button", { name: "Define new pesticide" }));
    const editor = Testing.screen.getByRole("dialog", { name: "Pesticide editor" });
    await user.type(Testing.within(editor).getByRole("textbox", { name: "Name" }), "Neem oil");
    await user.click(Testing.within(editor).getByRole("button", { name: "Save" }));
    await user.click(
      Testing.within(editor).getByRole("button", { name: "Collapse pesticide editor" }),
    );
    await Testing.waitFor(() => {
      expect(editor).not.toBeInTheDocument();
    });

    finishSave({ kind: "added", entry: neem });
    await save;

    expect(Testing.screen.getByRole("dialog", { name: "Operation editor" })).toBe(operation);
    expect(operation).toHaveProperty("inert", false);
    expect(calls.recorded).toEqual([
      [
        "addPesticide",
        { name: Journal.parsePesticideName("Neem oil"), type: "fungicide", maybeInfo: null },
      ],
    ]);
  });
});

interface SheetCalls {
  readonly recorded: (readonly unknown[])[];
}

function buildOperationSheet(
  calls: SheetCalls,
  scenario: {
    readonly target?: OperationTarget;
    readonly substrateComponents?: readonly Journal.SubstrateComponent[];
    readonly substrateMixes?: readonly Journal.SubstrateMix[];
    readonly pesticides?: readonly Journal.Pesticide[];
    readonly saveError?: string;
    readonly saved?: unknown;
    readonly archive?: () => Promise<unknown>;
    readonly addSubstrateMix?: () => Promise<Journal.AddSubstrateMixResult>;
    readonly addPesticide?: () => Promise<Journal.CatalogAddResult<Journal.Pesticide>>;
    readonly deleteConfirming?: Accessor<boolean>;
  },
) {
  const pending = () => new Promise<never>(() => undefined);
  const record =
    (name: string, respond: () => Promise<unknown> = pending) =>
    (...args: readonly unknown[]) => {
      calls.recorded.push([name, ...args]);
      return respond() as Promise<never>;
    };
  const saved = () => Promise.resolve(scenario.saved);
  return Testing.render(() => (
    <OperationSheet
      target={scenario.target ?? { kind: "log", plant: Journal.parsePlantId("p1") }}
      substrateComponents={scenario.substrateComponents ?? []}
      substrateMixes={scenario.substrateMixes ?? []}
      pesticides={scenario.pesticides ?? []}
      saveError={scenario.saveError}
      onSubmit={record("submit", () => Promise.resolve())}
      onAddSubstrateComponent={record("addSubstrateComponent", saved)}
      onEditSubstrateComponent={record("editSubstrateComponent", saved)}
      onArchiveSubstrateComponent={record("archiveSubstrateComponent", scenario.archive)}
      onAddSubstrateMix={record("addSubstrateMix", scenario.addSubstrateMix)}
      onRequestDeleteSubstrateMix={(mix) => {
        calls.recorded.push(["requestDeleteSubstrateMix", mix]);
      }}
      onAddPesticide={record("addPesticide", scenario.addPesticide)}
      onEditPesticide={record("editPesticide", saved)}
      onArchivePesticide={record("archivePesticide", scenario.archive)}
      onCancel={() => {
        calls.recorded.push(["cancel"]);
      }}
      deleteConfirming={scenario.deleteConfirming?.()}
    />
  ));
}
