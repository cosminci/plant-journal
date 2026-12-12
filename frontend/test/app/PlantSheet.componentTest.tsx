import * as Testing from "@solidjs/testing-library";
import userEvent from "@testing-library/user-event";
import { createSignal } from "solid-js";
import type { Accessor } from "solid-js";
import { describe, expect, it } from "vitest";
import { PlantSheet, type PlantTarget } from "../../src/app/PlantSheet";
import * as Journal from "../../src/domain/Journal";

describe("PlantSheet", () => {
  const perlite: Journal.SubstrateComponent = {
    id: Journal.parseSubstrateComponentId("00000000-0000-4000-8000-000000000003"),
    data: { name: Journal.parseSubstrateComponentName("Perlite"), maybeInfo: null },
    status: "active",
  };
  const perliteOnly = Journal.makeSubstrate([
    { component: perlite.id, share: Journal.parsePercentage(100) },
  ]);

  it("should submit trimmed details for a new plant", async () => {
    const user = userEvent.setup();
    const calls: SheetCalls = { recorded: [] };
    buildPlantSheet(calls, { components: () => [perlite] });
    const dialog = Testing.screen.getByRole("dialog", { name: "Plant editor" });
    const focusOnOpen = document.activeElement;
    await user.type(Testing.screen.getByRole("textbox", { name: "Species" }), " Aloe vera ");
    await user.type(
      Testing.screen.getByRole("textbox", { name: "Nickname (optional)" }),
      " Spike ",
    );
    await user.type(Testing.screen.getByRole("textbox", { name: "Location" }), " Office ");

    await user.click(Testing.screen.getByRole("button", { name: "Save plant" }));

    expect(focusOnOpen).toBe(dialog);
    expect(Testing.within(dialog).getByRole("heading", { name: "Add plant" })).toBeInTheDocument();
    expect(Testing.screen.queryByRole("button", { name: "Move to cemetery" })).toBeNull();
    expect(Testing.screen.queryByRole("button", { name: "Dormancy" })).toBeNull();
    expect(calls.recorded).toEqual([
      [
        "submit",
        {
          species: Journal.parseSpecies("Aloe vera"),
          maybeNickname: Journal.parseNickname("Spike"),
          location: Journal.parseLocation("Office"),
          substrate: perliteOnly,
        },
      ],
    ]);
  });

  it("should prefill an edited plant and submit its revised details", async () => {
    const user = userEvent.setup();
    const calls: SheetCalls = { recorded: [] };
    buildPlantSheet(calls, {
      target: { kind: "edit", plant: fern(perliteOnly) },
      components: () => [perlite],
    });
    const prefilled = [
      Testing.screen.getByRole("textbox", { name: "Species" }),
      Testing.screen.getByRole("textbox", { name: "Nickname (optional)" }),
      Testing.screen.getByRole("textbox", { name: "Location" }),
      Testing.screen.getByRole("spinbutton", { name: "Component 1 share" }),
    ].map((field) => (field as HTMLInputElement).value);
    await user.clear(Testing.screen.getByRole("textbox", { name: "Nickname (optional)" }));
    await user.clear(Testing.screen.getByRole("textbox", { name: "Location" }));
    await user.type(Testing.screen.getByRole("textbox", { name: "Location" }), "Living room");

    await user.click(Testing.screen.getByRole("button", { name: "Save" }));

    expect(prefilled).toEqual(["Ficus lyrata", "Fern", "Balcony", "100"]);
    expect(Testing.screen.getByRole("heading", { name: "Edit plant" })).toBeInTheDocument();
    expect(calls.recorded).toEqual([
      [
        "submit",
        {
          species: Journal.parseSpecies("Ficus lyrata"),
          maybeNickname: null,
          location: Journal.parseLocation("Living room"),
          substrate: perliteOnly,
        },
      ],
    ]);
  });

  it.each([
    {
      species: " ",
      location: "Office",
      share: "100",
      message: "Enter a species.",
      descriptions: ["Enter a species.", ""],
    },
    {
      species: "Aloe",
      location: " ",
      share: "100",
      message: "Enter a location.",
      descriptions: ["", "Enter a location."],
    },
    {
      species: "Aloe",
      location: "Office",
      share: "101",
      message: "Each substrate share must be a whole number from 1 to 100%.",
      descriptions: ["", ""],
    },
  ])("should refuse to submit and explain: $message", async (row) => {
    const user = userEvent.setup();
    const calls: SheetCalls = { recorded: [] };
    buildPlantSheet(calls, { components: () => [perlite] });
    const species = Testing.screen.getByRole("textbox", { name: "Species" });
    const location = Testing.screen.getByRole("textbox", { name: "Location" });
    await user.type(species, row.species);
    await user.type(location, row.location);
    const share = Testing.screen.getByRole("spinbutton", { name: "Component 1 share" });
    await user.clear(share);
    await user.type(share, row.share);

    await user.click(Testing.screen.getByRole("button", { name: "Save plant" }));

    expect(Testing.screen.getByRole("alert")).toHaveTextContent(row.message);
    expect(species).toHaveAccessibleDescription(row.descriptions[0]);
    expect(location).toHaveAccessibleDescription(row.descriptions[1]);
    expect(calls.recorded).toEqual([]);
  });

  it("should block saving and closing while a save is pending", async () => {
    const user = userEvent.setup();
    const calls: SheetCalls = { recorded: [] };
    buildPlantSheet(calls, {
      target: { kind: "edit", plant: fern(perliteOnly) },
      components: () => [perlite],
      submit: () => new Promise<never>(() => undefined),
      archive: true,
      dormancy: [],
    });
    await user.click(Testing.screen.getByRole("button", { name: "Save" }));

    await user.keyboard("{Escape}");

    const disabled = ["Saving…", "Collapse plant editor", "Move to cemetery", "Dormancy"].map(
      (name) => Testing.screen.getByRole("button", { name }).hasAttribute("disabled"),
    );
    expect(disabled).toEqual([true, true, true, true]);
    expect(Testing.screen.getByRole("dialog", { name: "Plant editor" })).toBeInTheDocument();
    expect(calls.recorded).toEqual([["submit", expect.anything()]]);
  });

  it("should show the caller's save error", () => {
    buildPlantSheet({ recorded: [] }, { saveError: "The plant could not be saved." });

    expect(Testing.screen.getByRole("alert")).toHaveTextContent("The plant could not be saved.");
  });

  it.each([
    { target: { kind: "add" } as const, completed: false, opener: "Add plant" },
    { target: { kind: "add" } as const, completed: true, opener: "Garden" },
    {
      target: { kind: "edit", plant: fern(perliteOnly) } as const,
      completed: false,
      opener: "Edit Fern",
    },
  ])(
    "should ask the caller to close on Escape and return focus to $opener",
    async ({ target, completed, opener }) => {
      const user = userEvent.setup();
      const calls: SheetCalls = { recorded: [] };
      buildPlantSheet(calls, { target, completed, components: () => [perlite] });

      await user.keyboard("{Escape}");

      await Testing.waitFor(() => {
        expect(Testing.screen.queryByRole("dialog", { name: "Plant editor" })).toBeNull();
      });
      expect(Testing.screen.getByRole("button", { name: opener })).toHaveFocus();
      expect(calls.recorded).toEqual([["cancel"]]);
    },
  );

  it("should ask the caller to close from the collapse control", async () => {
    const user = userEvent.setup();
    const calls: SheetCalls = { recorded: [] };
    buildPlantSheet(calls, {});

    await user.click(Testing.screen.getByRole("button", { name: "Collapse plant editor" }));

    await Testing.waitFor(() => {
      expect(calls.recorded).toEqual([["cancel"]]);
    });
  });

  const pumice: Journal.SubstrateComponent = {
    id: Journal.parseSubstrateComponentId("00000000-0000-4000-8000-000000000005"),
    data: { name: Journal.parseSubstrateComponentName("Pumice"), maybeInfo: null },
    status: "active",
  };

  it.each([
    { catalog: [], substrate: [pumice.id] },
    { catalog: [perlite], substrate: [perlite.id] },
  ])(
    "should define a component and keep the mix as $substrate when the catalog held $catalog.length",
    async ({ catalog, substrate }) => {
      const user = userEvent.setup();
      const calls: SheetCalls = { recorded: [] };
      const [components, setComponents] =
        createSignal<readonly Journal.SubstrateComponent[]>(catalog);
      buildPlantSheet(calls, {
        components,
        saved: () => {
          setComponents([...catalog, pumice]);
          return Promise.resolve({ kind: "added", entry: pumice });
        },
      });
      await user.click(Testing.screen.getByRole("button", { name: "Define new component" }));
      const editor = Testing.screen.getByRole("dialog", { name: "Substrate component editor" });
      await user.type(Testing.within(editor).getByRole("textbox", { name: "Name" }), "Pumice");

      await user.click(Testing.within(editor).getByRole("button", { name: "Save" }));

      await Testing.waitFor(() => {
        expect(editor).not.toBeInTheDocument();
      });
      const parts = Testing.screen
        .getAllByRole<HTMLSelectElement>("combobox", { name: /^Component \d$/ })
        .map((part) => part.value);
      expect(parts).toEqual(substrate);
      expect(calls.recorded).toEqual([
        ["addComponent", { name: pumice.data.name, maybeInfo: null }],
      ]);
    },
  );

  it("should save an edited component and return to the plant editor", async () => {
    const user = userEvent.setup();
    const calls: SheetCalls = { recorded: [] };
    buildPlantSheet(calls, {
      components: () => [perlite],
      saved: () => Promise.resolve({ kind: "edited", entry: perlite }),
    });
    await user.click(Testing.screen.getByRole("button", { name: "Edit Perlite" }));
    const editor = Testing.screen.getByRole("dialog", { name: "Substrate component editor" });

    await user.click(Testing.within(editor).getByRole("button", { name: "Save" }));

    await Testing.waitFor(() => {
      expect(editor).not.toBeInTheDocument();
    });
    expect(calls.recorded).toEqual([["editComponent", perlite.id, perlite.data]]);
  });

  it("should close the component editor once its component is archived", async () => {
    const user = userEvent.setup();
    const calls: SheetCalls = { recorded: [] };
    buildPlantSheet(calls, {
      components: () => [perlite],
      archiveComponent: () =>
        Promise.resolve({ kind: "archived", entry: { ...perlite, status: "archived" } }),
    });
    const plantEditor = Testing.screen.getByRole("dialog", { name: "Plant editor" });
    await user.click(Testing.screen.getByRole("button", { name: "Edit Perlite" }));
    await user.click(Testing.screen.getByRole("button", { name: "Archive" }));

    await user.click(Testing.screen.getByRole("button", { name: "Archive permanently" }));

    await Testing.waitFor(() => {
      expect(
        Testing.screen.queryByRole("dialog", { name: "Substrate component editor" }),
      ).toBeNull();
    });
    expect(Testing.screen.queryByRole("alertdialog")).toBeNull();
    expect(plantEditor).toHaveAttribute("aria-modal", "true");
    expect(calls.recorded).toEqual([["archiveComponent", perlite.id]]);
  });

  it.each([
    {
      archiveComponent: () => Promise.resolve({ kind: "alreadyArchived" as const }),
      message: "This substrate component was already archived.",
    },
    {
      archiveComponent: () =>
        Promise.resolve({ kind: "archiveFailed" as const, reason: new Error("private details") }),
      message: "The substrate component could not be archived.",
    },
    {
      archiveComponent: () => Promise.reject(new Error("private details")),
      message: "The substrate component could not be archived.",
    },
  ])(
    "should explain a failed archive without its reason: $message",
    async ({ archiveComponent, message }) => {
      const user = userEvent.setup();
      buildPlantSheet({ recorded: [] }, { components: () => [perlite], archiveComponent });
      await user.click(Testing.screen.getByRole("button", { name: "Edit Perlite" }));
      await user.click(Testing.screen.getByRole("button", { name: "Archive" }));

      await user.click(Testing.screen.getByRole("button", { name: "Archive permanently" }));

      expect(await Testing.screen.findByRole("alert")).toHaveTextContent(message);
      expect(Testing.screen.queryByText("private details")).toBeNull();
      expect(
        Testing.screen.getByRole("dialog", { name: "Substrate component editor" }),
      ).toBeInTheDocument();
    },
  );

  it("should dismiss one layer per Escape: archive confirmation, component editor, then the plant editor", async () => {
    const user = userEvent.setup();
    const calls: SheetCalls = { recorded: [] };
    buildPlantSheet(calls, { components: () => [perlite] });
    const plantEditor = Testing.screen.getByRole("dialog", { name: "Plant editor" });
    const opener = Testing.screen.getByRole("button", { name: "Edit Perlite" });
    await user.click(opener);
    const editor = Testing.screen.getByRole("dialog", { name: "Substrate component editor" });
    const coveredModality = [plantEditor.getAttribute("aria-modal"), plantEditor.inert];
    await user.click(Testing.within(editor).getByRole("button", { name: "Archive" }));

    await user.keyboard("{Escape}");
    const confirmationAfterFirstEscape = Testing.screen.queryByRole("alertdialog");
    const editorAfterFirstEscape = Testing.screen.queryByRole("dialog", {
      name: "Substrate component editor",
    });
    await user.keyboard("{Escape}");
    await Testing.waitFor(() => {
      expect(opener).toHaveFocus();
    });
    const callsAfterSecondEscape = [...calls.recorded];
    await user.keyboard("{Escape}");

    expect(coveredModality).toEqual([null, true]);
    expect(confirmationAfterFirstEscape).toBeNull();
    expect(editorAfterFirstEscape).toBe(editor);
    expect(editor).not.toBeInTheDocument();
    expect(callsAfterSecondEscape).toEqual([]);
    await Testing.waitFor(() => {
      expect(calls.recorded).toEqual([["cancel"]]);
    });
  });

  const barkMix: Journal.SubstrateMix = {
    id: Journal.parseSubstrateMixId("00000000-0000-4000-8000-000000000011"),
    name: Journal.parseSubstrateMixName("Bark mix"),
    maybeNotes: null,
    substrate: Journal.makeSubstrate([
      { component: pumice.id, share: Journal.parsePercentage(100) },
    ]),
  };

  it("should save the current substrate as a named mix", async () => {
    const user = userEvent.setup();
    const calls: SheetCalls = { recorded: [] };
    buildPlantSheet(calls, {
      components: () => [perlite],
      addMix: () => Promise.resolve({ kind: "added", entry: barkMix }),
    });
    await user.click(Testing.screen.getByRole("button", { name: "Save mix" }));
    const sheet = Testing.screen.getByRole("dialog", { name: "Save substrate mix" });
    await user.type(Testing.within(sheet).getByRole("textbox", { name: "Name" }), "Perlite mix");

    await user.click(Testing.within(sheet).getByRole("button", { name: "Save" }));

    await Testing.waitFor(() => {
      expect(sheet).not.toBeInTheDocument();
    });
    expect(calls.recorded).toEqual([
      ["addMix", Journal.parseSubstrateMixName("Perlite mix"), null, perliteOnly],
    ]);
  });

  it("should load a saved mix in place of the current substrate and pass on delete requests", async () => {
    const user = userEvent.setup();
    const calls: SheetCalls = { recorded: [] };
    buildPlantSheet(calls, { components: () => [perlite, pumice], mixes: [barkMix] });
    await user.click(Testing.screen.getByRole("button", { name: "Load saved mix" }));
    const loader = Testing.screen.getByRole("dialog", { name: "Load substrate mix" });
    await user.click(Testing.within(loader).getByRole("button", { name: "Delete Bark mix" }));

    await user.click(Testing.within(loader).getByRole("button", { name: "Load" }));

    await Testing.waitFor(() => {
      expect(loader).not.toBeInTheDocument();
    });
    expect(Testing.screen.getByRole("combobox", { name: "Component 1" })).toHaveValue(pumice.id);
    expect(calls.recorded).toEqual([["requestDeleteMix", barkMix]]);
  });

  it("should return to the plant editor unchanged when the mix loader is collapsed", async () => {
    const user = userEvent.setup();
    const calls: SheetCalls = { recorded: [] };
    buildPlantSheet(calls, { components: () => [perlite, pumice], mixes: [barkMix] });
    const opener = Testing.screen.getByRole("button", { name: "Load saved mix" });
    await user.click(opener);
    const loader = Testing.screen.getByRole("dialog", { name: "Load substrate mix" });

    await user.click(
      Testing.within(loader).getByRole("button", { name: "Collapse load mix editor" }),
    );

    await Testing.waitFor(() => {
      expect(opener).toHaveFocus();
    });
    expect(loader).not.toBeInTheDocument();
    expect(Testing.screen.getByRole("combobox", { name: "Component 1" })).toHaveValue(perlite.id);
    expect(calls.recorded).toEqual([]);
  });

  it("should ask the caller to move the plant to the cemetery", async () => {
    const user = userEvent.setup();
    const calls: SheetCalls = { recorded: [] };
    buildPlantSheet(calls, { target: { kind: "edit", plant: fern(perliteOnly) }, archive: true });

    await user.click(Testing.screen.getByRole("button", { name: "Move to cemetery" }));

    expect(calls.recorded).toEqual([["archive"]]);
  });

  it.each([
    { confirming: "archiveConfirming" as const, inert: true, modal: null },
    { confirming: "deleteMixConfirming" as const, inert: false, modal: "true" },
  ])(
    "should keep the plant editor open on Escape while the caller's $confirming shows",
    async ({ confirming, inert, modal }) => {
      const user = userEvent.setup();
      const calls: SheetCalls = { recorded: [] };
      buildPlantSheet(calls, { [confirming]: true });
      const plantEditor = Testing.screen.getByRole("dialog", { name: "Plant editor" });

      await user.keyboard("{Escape}");

      expect(Testing.screen.getByRole("dialog", { name: "Plant editor" })).toBe(plantEditor);
      expect([plantEditor.inert, plantEditor.getAttribute("aria-modal")]).toEqual([inert, modal]);
      expect(calls.recorded).toEqual([]);
    },
  );

  it("should save dormancy from its sheet, hold the plant editor open meanwhile, then return to it", async () => {
    const user = userEvent.setup();
    const calls: SheetCalls = { recorded: [] };
    let finishSave!: (result: Journal.EditDormancyResult) => void;
    const save = new Promise<Journal.EditDormancyResult>((resolve) => {
      finishSave = resolve;
    });
    buildPlantSheet(calls, {
      target: { kind: "edit", plant: fern(perliteOnly) },
      dormancy: [],
      saveDormancy: () => save,
    });
    const opener = Testing.screen.getByRole("button", { name: "Dormancy" });
    await user.click(opener);
    const sheet = Testing.screen.getByRole("dialog", { name: "Dormancy" });
    await user.click(Testing.within(sheet).getByRole("button", { name: "Start dormancy" }));
    const confirmation = Testing.screen.getByRole("alertdialog", { name: "Start dormancy" });
    await user.click(Testing.within(confirmation).getByRole("button", { name: "Start dormancy" }));
    await user.keyboard("{Escape}");
    const sheetWhileSaving = Testing.screen.queryByRole("dialog", { name: "Dormancy" });

    finishSave({ kind: "edited", periods: [] });
    await save;
    await Testing.waitFor(() => {
      expect(Testing.screen.queryByRole("alertdialog")).toBeNull();
    });
    await user.click(
      Testing.within(sheet).getByRole("button", { name: "Collapse dormancy editor" }),
    );

    await Testing.waitFor(() => {
      expect(sheet).not.toBeInTheDocument();
    });
    expect(sheetWhileSaving).toBe(sheet);
    expect(opener).toHaveFocus();
    expect(Testing.screen.getByRole("dialog", { name: "Plant editor" })).toHaveAttribute(
      "aria-modal",
      "true",
    );
    expect(calls.recorded).toEqual([["saveDormancy", { kind: "start" }]]);
  });
});

const fern = (substrate: Journal.Substrate): Journal.Plant => ({
  id: Journal.parsePlantId("p1"),
  registeredAt: Journal.parseInstant("2026-02-01T00:00:00Z"),
  details: {
    species: Journal.parseSpecies("Ficus lyrata"),
    maybeNickname: Journal.parseNickname("Fern"),
    location: Journal.parseLocation("Balcony"),
    substrate,
    status: "active",
  },
});

interface SheetCalls {
  readonly recorded: (readonly unknown[])[];
}

function buildPlantSheet(
  calls: SheetCalls,
  scenario: {
    readonly target?: PlantTarget;
    readonly completed?: boolean;
    readonly components?: Accessor<readonly Journal.SubstrateComponent[]>;
    readonly mixes?: readonly Journal.SubstrateMix[];
    readonly saveError?: string;
    readonly submit?: () => Promise<void>;
    readonly saved?: () => Promise<unknown>;
    readonly archiveComponent?: () => Promise<unknown>;
    readonly addMix?: () => Promise<Journal.AddSubstrateMixResult>;
    readonly archive?: boolean;
    readonly archiveConfirming?: boolean;
    readonly deleteMixConfirming?: boolean;
    readonly dormancy?: readonly Journal.DormancyPeriod[];
    readonly saveDormancy?: () => Promise<Journal.EditDormancyResult>;
  },
) {
  const pending = () => new Promise<never>(() => undefined);
  const record =
    (name: string, respond: () => Promise<unknown> = pending) =>
    (...args: readonly unknown[]) => {
      calls.recorded.push([name, ...args]);
      return respond() as Promise<never>;
    };
  const dormancy = scenario.dormancy;
  const [open, setOpen] = createSignal(true);
  return Testing.render(() => (
    <>
      <button id="add-plant">Add plant</button>
      <button id="garden-toggle">Garden</button>
      <button id="edit-plant-p1">Edit Fern</button>
      {open() && (
        <PlantSheet
          target={scenario.target ?? { kind: "add" }}
          components={scenario.components?.() ?? []}
          substrateMixes={scenario.mixes ?? []}
          saveError={scenario.saveError}
          completed={scenario.completed ?? false}
          onSubmit={record("submit", scenario.submit ?? (() => Promise.resolve()))}
          onAddComponent={record("addComponent", scenario.saved)}
          onEditComponent={record("editComponent", scenario.saved)}
          onArchiveComponent={record("archiveComponent", scenario.archiveComponent)}
          onAddSubstrateMix={record("addMix", scenario.addMix)}
          onRequestDeleteSubstrateMix={(mix) => {
            calls.recorded.push(["requestDeleteMix", mix]);
          }}
          onCancel={() => {
            calls.recorded.push(["cancel"]);
            setOpen(false);
          }}
          deleteMixConfirming={scenario.deleteMixConfirming}
          dormancy={
            dormancy === undefined
              ? undefined
              : { periods: dormancy, onSave: record("saveDormancy", scenario.saveDormancy) }
          }
          archive={
            scenario.archive === true
              ? { id: "archive-plant-p1", request: () => calls.recorded.push(["archive"]) }
              : undefined
          }
          archiveConfirming={scenario.archiveConfirming}
        />
      )}
    </>
  ));
}
