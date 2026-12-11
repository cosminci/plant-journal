import { cleanup, render, screen, waitFor, within } from "@solidjs/testing-library";
import userEvent from "@testing-library/user-event";
import { createSignal } from "solid-js";
import { describe, expect, it, vi } from "vitest";
import { PlantSheet } from "../../src/app/PlantSheet";
import * as Journal from "../../src/domain/Journal";

const perlite: Journal.SubstrateComponent = {
  id: Journal.parseSubstrateComponentId("00000000-0000-4000-8000-000000000003"),
  data: { name: Journal.parseSubstrateComponentName("Perlite"), maybeInfo: null },
  status: "active",
};

const noOpArchiveComponent = () =>
  Promise.resolve({ kind: "archiveFailed" as const, reason: new Error("offline") });

describe("PlantSheet", () => {
  it("should validate details and substrate before submitting a new plant", async () => {
    const user = userEvent.setup();
    const onSubmit = vi
      .fn<(_details: Journal.NewPlantDetails) => Promise<void>>()
      .mockResolvedValue(undefined);
    const { unmount } = render(() => (
      <PlantSheet
        target={{ kind: "add" }}
        components={[perlite]}
        saveError={undefined}
        completed={false}
        onSubmit={onSubmit}
        onAddComponent={() => Promise.resolve({ kind: "addFailed", reason: new Error("offline") })}
        onEditComponent={() =>
          Promise.resolve({ kind: "editFailed", reason: new Error("offline") })
        }
        onArchiveComponent={noOpArchiveComponent}
        substrateMixes={[]}
        onAddSubstrateMix={() =>
          Promise.resolve({ kind: "addFailed" as const, reason: new Error("offline") })
        }
        onRequestDeleteSubstrateMix={() => undefined}
        onCancel={() => undefined}
      />
    ));
    const dialog = screen.getByRole("dialog", { name: "Plant editor" });
    expect(dialog).toHaveFocus();
    await user.click(within(dialog).getByRole("button", { name: "Save plant" }));
    expect(within(dialog).getByRole("alert")).toHaveTextContent("Enter a species.");
    expect(within(dialog).getByRole("textbox", { name: "Species" })).toHaveAccessibleDescription(
      "Enter a species.",
    );
    await user.clear(within(dialog).getByRole("textbox", { name: "Species" }));
    await user.type(within(dialog).getByRole("textbox", { name: "Species" }), " Aloe vera ");
    await user.click(within(dialog).getByRole("button", { name: "Save plant" }));
    expect(within(dialog).getByRole("alert")).toHaveTextContent("Enter a location.");
    await user.clear(within(dialog).getByRole("textbox", { name: "Location" }));
    await user.type(within(dialog).getByRole("textbox", { name: "Location" }), " Office ");
    await user.clear(within(dialog).getByRole("textbox", { name: "Nickname (optional)" }));
    await user.type(
      within(dialog).getByRole("textbox", { name: "Nickname (optional)" }),
      " Spike ",
    );
    await user.clear(within(dialog).getByRole("spinbutton", { name: "Component 1 share" }));
    await user.type(within(dialog).getByRole("spinbutton", { name: "Component 1 share" }), "101");
    await user.click(within(dialog).getByRole("button", { name: "Save plant" }));
    expect(within(dialog).getByRole("alert")).toHaveTextContent(
      "Each substrate share must be a whole number from 1 to 100%.",
    );
    expect(onSubmit).not.toHaveBeenCalled();
    await user.clear(within(dialog).getByRole("spinbutton", { name: "Component 1 share" }));
    await user.type(within(dialog).getByRole("spinbutton", { name: "Component 1 share" }), "100");
    await user.click(within(dialog).getByRole("button", { name: "Save plant" }));

    const expectedDetails: Journal.NewPlantDetails = {
      species: Journal.parseSpecies("Aloe vera"),
      maybeNickname: Journal.parseNickname("Spike"),
      location: Journal.parseLocation("Office"),
      substrate: Journal.makeSubstrate([
        { component: perlite.id, share: Journal.parsePercentage(100) },
      ]),
    };
    expect(onSubmit).toHaveBeenCalledWith(expectedDetails);
    unmount();
  });

  it("should let a plant with no catalog entries define its first substrate component", async () => {
    const user = userEvent.setup();
    const [components, setComponents] = createSignal<readonly Journal.SubstrateComponent[]>([]);
    const onAddComponent = vi.fn<
      (
        _data: Journal.SubstrateComponentData,
      ) => Promise<Journal.CatalogAddResult<Journal.SubstrateComponent>>
    >(() => {
      setComponents([perlite]);
      return Promise.resolve({ kind: "added", entry: perlite });
    });
    render(() => (
      <PlantSheet
        target={{ kind: "add" }}
        components={components()}
        saveError={undefined}
        completed={false}
        onSubmit={() => Promise.resolve()}
        onAddComponent={onAddComponent}
        onEditComponent={() =>
          Promise.resolve({ kind: "editFailed", reason: new Error("offline") })
        }
        onArchiveComponent={noOpArchiveComponent}
        substrateMixes={[]}
        onAddSubstrateMix={() =>
          Promise.resolve({ kind: "addFailed" as const, reason: new Error("offline") })
        }
        onRequestDeleteSubstrateMix={() => undefined}
        onCancel={() => undefined}
      />
    ));
    await user.clear(screen.getByRole("textbox", { name: "Species" }));
    await user.type(screen.getByRole("textbox", { name: "Species" }), "Aloe");
    await user.clear(screen.getByRole("textbox", { name: "Location" }));
    await user.type(screen.getByRole("textbox", { name: "Location" }), "Office");
    await user.click(screen.getByRole("button", { name: "Save plant" }));
    expect(screen.getByRole("alert")).toHaveTextContent("Add at least one substrate component.");
    await user.click(screen.getByRole("button", { name: "Define new component" }));
    await user.keyboard("{Escape}");
    await vi.waitFor(() => {
      expect(screen.queryByRole("dialog", { name: "Substrate component editor" })).toBeNull();
    });
    await user.click(screen.getByRole("button", { name: "Define new component" }));
    const reopenedEditor = screen.getByRole("dialog", { name: "Substrate component editor" });
    await user.tab();
    expect(
      within(reopenedEditor).getByRole("heading", { name: "Add substrate component" }),
    ).toBeInTheDocument();
    await user.clear(within(reopenedEditor).getByRole("textbox", { name: "Name" }));
    await user.type(within(reopenedEditor).getByRole("textbox", { name: "Name" }), "Perlite");
    await user.click(within(reopenedEditor).getByRole("button", { name: "Save" }));

    await vi.waitFor(() => {
      expect(onAddComponent).toHaveBeenCalledOnce();
    });
    expect(screen.getByRole("combobox", { name: "Component 1" })).toHaveValue(perlite.id);
  });

  it("should reject components removed from the catalog and let users edit the mix", async () => {
    const user = userEvent.setup();
    const [components, setComponents] = createSignal<readonly Journal.SubstrateComponent[]>([
      perlite,
    ]);
    const onEditComponent = vi.fn(() =>
      Promise.resolve({ kind: "edited" as const, entry: perlite }),
    );
    render(() => (
      <PlantSheet
        target={{ kind: "add" }}
        components={components()}
        saveError={undefined}
        completed={false}
        onSubmit={() => Promise.resolve()}
        onAddComponent={() => Promise.resolve({ kind: "addFailed", reason: new Error("offline") })}
        onEditComponent={onEditComponent}
        onArchiveComponent={noOpArchiveComponent}
        substrateMixes={[]}
        onAddSubstrateMix={() =>
          Promise.resolve({ kind: "addFailed" as const, reason: new Error("offline") })
        }
        onRequestDeleteSubstrateMix={() => undefined}
        onCancel={() => undefined}
      />
    ));
    await user.click(screen.getByRole("button", { name: "Edit Perlite" }));
    const editor = screen.getByRole("dialog", { name: "Substrate component editor" });
    await user.click(within(editor).getByRole("button", { name: "Save" }));
    await vi.waitFor(() => {
      expect(onEditComponent).toHaveBeenCalledOnce();
      expect(screen.queryByRole("dialog", { name: "Substrate component editor" })).toBeNull();
    });

    setComponents([]);
    await user.clear(screen.getByRole("textbox", { name: "Species" }));
    await user.type(screen.getByRole("textbox", { name: "Species" }), "Aloe");
    await user.clear(screen.getByRole("textbox", { name: "Location" }));
    await user.type(screen.getByRole("textbox", { name: "Location" }), "Office");
    await user.click(screen.getByRole("button", { name: "Save plant" }));

    expect(screen.getByRole("alert")).toHaveTextContent("Choose known substrate components.");

    setComponents([{ ...perlite, status: "archived" }]);
    await user.click(screen.getByRole("button", { name: "Save plant" }));

    expect(screen.getByRole("alert")).toHaveTextContent("Choose active substrate components.");
  });

  it("should archive a component from within its editor and close the editor", async () => {
    const user = userEvent.setup();
    const onArchiveComponent = vi.fn().mockResolvedValueOnce({
      kind: "archived" as const,
      entry: { ...perlite, status: "archived" as const },
    });
    render(() => (
      <PlantSheet
        target={{ kind: "add" }}
        components={[perlite]}
        saveError={undefined}
        completed={false}
        onSubmit={() => Promise.resolve()}
        onAddComponent={() => Promise.resolve({ kind: "addFailed", reason: new Error("offline") })}
        onEditComponent={() =>
          Promise.resolve({ kind: "editFailed", reason: new Error("offline") })
        }
        onArchiveComponent={onArchiveComponent}
        substrateMixes={[]}
        onAddSubstrateMix={() =>
          Promise.resolve({ kind: "addFailed" as const, reason: new Error("offline") })
        }
        onRequestDeleteSubstrateMix={() => undefined}
        onCancel={() => undefined}
      />
    ));

    const opener = screen.getByRole("button", { name: "Edit Perlite" });
    opener.focus();
    await user.click(opener);
    const editor = screen.getByRole("dialog", { name: "Substrate component editor" });
    const fields = within(editor);
    const firstFocusable = fields.getByRole("button", { name: /collapse/i });
    const lastFocusable = fields.getByRole("button", { name: "Save" });
    firstFocusable.focus();
    await user.tab();
    expect(fields.getByRole("textbox", { name: "Name" })).toHaveFocus();
    await user.tab({ shift: true });
    expect(firstFocusable).toHaveFocus();
    await user.tab({ shift: true });
    expect(lastFocusable).toHaveFocus();
    await user.tab();
    expect(firstFocusable).toHaveFocus();

    const archive = fields.getByRole("button", { name: "Archive" });
    await user.click(archive);
    await user.keyboard("{Escape}");
    expect(screen.queryByRole("alertdialog")).toBeNull();
    expect(editor).toBeInTheDocument();
    await user.keyboard("{Escape}");
    await waitFor(() => {
      expect(editor).not.toBeInTheDocument();
    });
    expect(opener).toHaveFocus();

    await user.click(opener);
    await user.click(screen.getByRole("button", { name: "Archive" }));
    const warning = screen.getByRole("alertdialog");
    await user.click(within(warning).getByRole("button", { name: "Archive permanently" }));

    await waitFor(() => {
      expect(screen.queryByRole("dialog", { name: "Substrate component editor" })).toBeNull();
    });
    expect(screen.queryByRole("alertdialog")).toBeNull();
    expect(onArchiveComponent).toHaveBeenCalledWith(perlite.id);
  });

  it("should distinguish missing, already-archived, and failed archive outcomes without writing", async () => {
    const user = userEvent.setup();
    const renderWithArchiveResult = async (onArchiveComponent: () => Promise<unknown>) => {
      render(() => (
        <PlantSheet
          target={{ kind: "add" }}
          components={[perlite]}
          saveError={undefined}
          completed={false}
          onSubmit={() => Promise.resolve()}
          onAddComponent={() =>
            Promise.resolve({ kind: "addFailed", reason: new Error("offline") })
          }
          onEditComponent={() =>
            Promise.resolve({ kind: "editFailed", reason: new Error("offline") })
          }
          onArchiveComponent={onArchiveComponent as never}
          substrateMixes={[]}
          onAddSubstrateMix={() =>
            Promise.resolve({ kind: "addFailed" as const, reason: new Error("offline") })
          }
          onRequestDeleteSubstrateMix={() => undefined}
          onCancel={() => undefined}
        />
      ));
      await user.click(screen.getByRole("button", { name: "Edit Perlite" }));
      await user.click(screen.getByRole("button", { name: "Archive" }));
      const warning = screen.getByRole("alertdialog");
      await user.click(within(warning).getByRole("button", { name: "Archive permanently" }));
    };

    await renderWithArchiveResult(() => Promise.resolve({ kind: "componentMissing" }));
    expect(await screen.findByRole("alert")).toHaveTextContent(
      "This substrate component no longer exists.",
    );
    cleanup();

    await renderWithArchiveResult(() => Promise.resolve({ kind: "alreadyArchived" }));
    expect(await screen.findByRole("alert")).toHaveTextContent(
      "This substrate component was already archived.",
    );
    cleanup();

    await renderWithArchiveResult(() =>
      Promise.resolve({ kind: "archiveFailed", reason: new Error("private") }),
    );
    expect(await screen.findByRole("alert")).toHaveTextContent(
      "The substrate component could not be archived.",
    );
    expect(screen.queryByText("private")).not.toBeInTheDocument();
    cleanup();

    await renderWithArchiveResult(() => Promise.reject(new Error("private")));
    expect(await screen.findByRole("alert")).toHaveTextContent(
      "The substrate component could not be archived.",
    );
    expect(screen.queryByText("private")).not.toBeInTheDocument();
    expect(screen.getByRole("dialog", { name: "Substrate component editor" })).toBeInTheDocument();
  });

  it("should cancel archiving a component and restore focus without writing", async () => {
    const user = userEvent.setup();
    const onArchiveComponent = vi.fn();
    render(() => (
      <PlantSheet
        target={{ kind: "add" }}
        components={[perlite]}
        saveError={undefined}
        completed={false}
        onSubmit={() => Promise.resolve()}
        onAddComponent={() => Promise.resolve({ kind: "addFailed", reason: new Error("offline") })}
        onEditComponent={() =>
          Promise.resolve({ kind: "editFailed", reason: new Error("offline") })
        }
        onArchiveComponent={onArchiveComponent}
        substrateMixes={[]}
        onAddSubstrateMix={() =>
          Promise.resolve({ kind: "addFailed" as const, reason: new Error("offline") })
        }
        onRequestDeleteSubstrateMix={() => undefined}
        onCancel={() => undefined}
      />
    ));

    await user.click(screen.getByRole("button", { name: "Edit Perlite" }));
    const archiveControl = screen.getByRole("button", { name: "Archive" });
    archiveControl.focus();
    await user.click(archiveControl);
    const warning = screen.getByRole("alertdialog");
    await user.click(within(warning).getByRole("button", { name: "Cancel" }));

    await waitFor(() => {
      expect(archiveControl).toHaveFocus();
    });
    expect(screen.getByRole("dialog", { name: "Substrate component editor" })).toBeInTheDocument();
    expect(screen.queryByRole("alertdialog")).toBeNull();
    expect(onArchiveComponent).not.toHaveBeenCalled();
  });

  it("should keep the existing mix when defining an extra component for a stocked catalog", async () => {
    const user = userEvent.setup();
    const pumice: Journal.SubstrateComponent = {
      id: Journal.parseSubstrateComponentId("00000000-0000-4000-8000-000000000005"),
      data: { name: Journal.parseSubstrateComponentName("Pumice"), maybeInfo: null },
      status: "active",
    };
    const [components, setComponents] = createSignal<readonly Journal.SubstrateComponent[]>([
      perlite,
    ]);
    const onAddComponent = vi.fn<
      (
        _data: Journal.SubstrateComponentData,
      ) => Promise<Journal.CatalogAddResult<Journal.SubstrateComponent>>
    >(() => {
      setComponents([perlite, pumice]);
      return Promise.resolve({ kind: "added", entry: pumice });
    });
    render(() => (
      <PlantSheet
        target={{ kind: "add" }}
        components={components()}
        saveError={undefined}
        completed={false}
        onSubmit={() => Promise.resolve()}
        onAddComponent={onAddComponent}
        onEditComponent={() =>
          Promise.resolve({ kind: "editFailed", reason: new Error("offline") })
        }
        onArchiveComponent={noOpArchiveComponent}
        substrateMixes={[]}
        onAddSubstrateMix={() =>
          Promise.resolve({ kind: "addFailed" as const, reason: new Error("offline") })
        }
        onRequestDeleteSubstrateMix={() => undefined}
        onCancel={() => undefined}
      />
    ));
    expect(screen.getByRole("combobox", { name: "Component 1" })).toHaveValue(perlite.id);
    await user.click(screen.getByRole("button", { name: "Define new component" }));
    const editor = screen.getByRole("dialog", { name: "Substrate component editor" });
    await user.clear(within(editor).getByRole("textbox", { name: "Name" }));
    await user.type(within(editor).getByRole("textbox", { name: "Name" }), "Pumice");
    await user.click(within(editor).getByRole("button", { name: "Save" }));

    await vi.waitFor(() => {
      expect(onAddComponent).toHaveBeenCalledOnce();
      expect(screen.queryByRole("dialog", { name: "Substrate component editor" })).toBeNull();
    });
    expect(screen.getByRole("combobox", { name: "Component 1" })).toHaveValue(perlite.id);
    expect(screen.queryByRole("combobox", { name: "Component 2" })).toBeNull();
  });

  it("should collapse the nested editor before the plant sheet and restore focus", async () => {
    const user = userEvent.setup();
    const [open, setOpen] = createSignal(false);
    render(() => (
      <>
        <header class="masthead">
          <button id="add-plant" onClick={() => setOpen(true)}>
            Add plant
          </button>
        </header>
        {open() && (
          <PlantSheet
            target={{ kind: "add" }}
            components={[perlite]}
            saveError={undefined}
            completed={false}
            onSubmit={() => Promise.resolve()}
            onAddComponent={() =>
              Promise.resolve({ kind: "addFailed", reason: new Error("offline") })
            }
            onEditComponent={() =>
              Promise.resolve({ kind: "editFailed", reason: new Error("offline") })
            }
            onArchiveComponent={noOpArchiveComponent}
            substrateMixes={[]}
            onAddSubstrateMix={() =>
              Promise.resolve({ kind: "addFailed" as const, reason: new Error("offline") })
            }
            onRequestDeleteSubstrateMix={() => undefined}
            onCancel={() => {
              setOpen(false);
            }}
          />
        )}
      </>
    ));
    await user.click(screen.getByRole("button", { name: "Add plant" }));
    const dialog = screen.getByRole("dialog", { name: "Plant editor" });
    await user.tab({ shift: true });
    expect(within(dialog).getByRole("button", { name: "Save plant" })).toHaveFocus();
    await user.tab();
    expect(within(dialog).getByRole("button", { name: "Collapse plant editor" })).toHaveFocus();
    await user.tab();
    expect(within(dialog).getByRole("textbox", { name: "Species" })).toHaveFocus();
    const defineComponent = within(dialog).getByRole("button", { name: "Define new component" });
    await user.click(defineComponent);
    const editor = screen.getByRole("dialog", { name: "Substrate component editor" });
    expect(dialog).not.toHaveAttribute("aria-modal");
    await user.click(within(editor).getByRole("button", { name: "Collapse substrate editor" }));
    await vi.waitFor(() => {
      expect(editor).not.toBeInTheDocument();
      expect(defineComponent).toHaveFocus();
    });
    expect(dialog).toHaveAttribute("aria-modal", "true");
    await user.click(within(dialog).getByRole("button", { name: "Collapse plant editor" }));
    await vi.waitFor(() => {
      expect(screen.queryByRole("dialog", { name: "Plant editor" })).toBeNull();
    });
    expect(screen.getByRole("button", { name: "Add plant" })).toHaveFocus();
    await user.click(screen.getByRole("button", { name: "Add plant" }));
    await user.keyboard("{Escape}");
    await vi.waitFor(() => {
      expect(screen.queryByRole("dialog", { name: "Plant editor" })).toBeNull();
    });
    expect(screen.getByRole("button", { name: "Add plant" })).toHaveFocus();
  });

  it("should prefill and submit revised details for an active plant", async () => {
    const user = userEvent.setup();
    const plant: Journal.Plant = {
      id: Journal.parsePlantId("p1"),
      registeredAt: Journal.parseInstant("2026-02-01T00:00:00Z"),
      details: {
        species: Journal.parseSpecies("Ficus lyrata"),
        maybeNickname: Journal.parseNickname("Fern"),
        location: Journal.parseLocation("Balcony"),
        substrate: Journal.makeSubstrate([
          { component: perlite.id, share: Journal.parsePercentage(100) },
        ]),
        status: "active",
      },
    };
    const onSubmit = vi
      .fn<(_details: Journal.NewPlantDetails) => Promise<void>>()
      .mockResolvedValue(undefined);
    render(() => (
      <PlantSheet
        target={{ kind: "edit", plant }}
        components={[perlite]}
        saveError={undefined}
        completed={false}
        onSubmit={onSubmit}
        onAddComponent={() => Promise.resolve({ kind: "addFailed", reason: new Error("offline") })}
        onEditComponent={() =>
          Promise.resolve({ kind: "editFailed", reason: new Error("offline") })
        }
        onArchiveComponent={noOpArchiveComponent}
        substrateMixes={[]}
        onAddSubstrateMix={() =>
          Promise.resolve({ kind: "addFailed" as const, reason: new Error("offline") })
        }
        onRequestDeleteSubstrateMix={() => undefined}
        onCancel={() => undefined}
      />
    ));

    const dialog = screen.getByRole("dialog", { name: "Plant editor" });
    expect(within(dialog).getByRole("heading", { name: "Edit plant" })).toBeInTheDocument();
    expect(within(dialog).getByRole("textbox", { name: "Species" })).toHaveValue("Ficus lyrata");
    expect(within(dialog).getByRole("textbox", { name: "Nickname (optional)" })).toHaveValue(
      "Fern",
    );
    expect(within(dialog).getByRole("textbox", { name: "Location" })).toHaveValue("Balcony");
    expect(within(dialog).getByRole("spinbutton", { name: "Component 1 share" })).toHaveValue(100);
    await user.clear(within(dialog).getByRole("textbox", { name: "Location" }));
    await user.type(within(dialog).getByRole("textbox", { name: "Location" }), "Living room");
    await user.click(within(dialog).getByRole("button", { name: "Save" }));

    const expectedDetails: Journal.NewPlantDetails = {
      species: Journal.parseSpecies("Ficus lyrata"),
      maybeNickname: Journal.parseNickname("Fern"),
      location: Journal.parseLocation("Living room"),
      substrate: Journal.makeSubstrate([
        { component: perlite.id, share: Journal.parsePercentage(100) },
      ]),
    };
    expect(onSubmit).toHaveBeenCalledWith(expectedDetails);
  });

  it("should return focus to the plant's edit control after cancelling an edit", async () => {
    const user = userEvent.setup();
    const plant: Journal.Plant = {
      id: Journal.parsePlantId("p1"),
      registeredAt: Journal.parseInstant("2026-02-01T00:00:00Z"),
      details: {
        species: Journal.parseSpecies("Ficus lyrata"),
        maybeNickname: null,
        location: Journal.parseLocation("Balcony"),
        substrate: Journal.makeSubstrate([
          { component: perlite.id, share: Journal.parsePercentage(100) },
        ]),
        status: "active",
      },
    };
    const [open, setOpen] = createSignal(true);
    render(() => (
      <>
        <button id="edit-plant-p1">Edit Fern</button>
        {open() && (
          <PlantSheet
            target={{ kind: "edit", plant }}
            components={[perlite]}
            saveError={undefined}
            completed={false}
            onSubmit={() => Promise.resolve()}
            onAddComponent={() =>
              Promise.resolve({ kind: "addFailed", reason: new Error("offline") })
            }
            onEditComponent={() =>
              Promise.resolve({ kind: "editFailed", reason: new Error("offline") })
            }
            onArchiveComponent={noOpArchiveComponent}
            substrateMixes={[]}
            onAddSubstrateMix={() =>
              Promise.resolve({ kind: "addFailed" as const, reason: new Error("offline") })
            }
            onRequestDeleteSubstrateMix={() => undefined}
            onCancel={() => {
              setOpen(false);
            }}
          />
        )}
      </>
    ));

    await user.keyboard("{Escape}");
    await vi.waitFor(() => {
      expect(screen.queryByRole("dialog", { name: "Plant editor" })).toBeNull();
    });
    expect(screen.getByRole("button", { name: "Edit Fern" })).toHaveFocus();
  });

  it("should save the current substrate as a mix and load a saved mix back", async () => {
    const user = userEvent.setup();
    const pineBark: Journal.SubstrateComponent = {
      id: Journal.parseSubstrateComponentId("00000000-0000-4000-8000-000000000004"),
      data: { name: Journal.parseSubstrateComponentName("Pine bark"), maybeInfo: null },
      status: "active",
    };
    const savedMix: Journal.SubstrateMix = {
      id: Journal.parseSubstrateMixId("00000000-0000-4000-8000-000000000012"),
      name: Journal.parseSubstrateMixName("Perlite mix"),
      maybeNotes: null,
      substrate: Journal.makeSubstrate([
        { component: perlite.id, share: Journal.parsePercentage(100) },
      ]),
    };
    const existingMix: Journal.SubstrateMix = {
      id: Journal.parseSubstrateMixId("00000000-0000-4000-8000-000000000011"),
      name: Journal.parseSubstrateMixName("Bark mix"),
      maybeNotes: null,
      substrate: Journal.makeSubstrate([
        { component: pineBark.id, share: Journal.parsePercentage(100) },
      ]),
    };
    const onAddSubstrateMix = vi.fn().mockResolvedValue({ kind: "added", entry: savedMix });
    const onRequestDeleteSubstrateMix = vi.fn();
    render(() => (
      <PlantSheet
        target={{ kind: "add" }}
        components={[perlite, pineBark]}
        substrateMixes={[existingMix]}
        saveError={undefined}
        completed={false}
        onSubmit={() => Promise.resolve()}
        onAddComponent={() => Promise.resolve({ kind: "addFailed", reason: new Error("offline") })}
        onEditComponent={() =>
          Promise.resolve({ kind: "editFailed", reason: new Error("offline") })
        }
        onArchiveComponent={noOpArchiveComponent}
        onAddSubstrateMix={onAddSubstrateMix}
        onRequestDeleteSubstrateMix={onRequestDeleteSubstrateMix}
        onCancel={() => undefined}
      />
    ));

    await user.click(screen.getByRole("button", { name: "Save mix" }));
    const saveSheet = screen.getByRole("dialog", { name: "Save substrate mix" });
    await user.clear(within(saveSheet).getByRole("textbox", { name: "Name" }));
    await user.type(within(saveSheet).getByRole("textbox", { name: "Name" }), "Perlite mix");
    await user.click(within(saveSheet).getByRole("button", { name: "Save" }));
    await waitFor(() => {
      expect(screen.queryByRole("dialog", { name: "Save substrate mix" })).toBeNull();
    });
    expect(onAddSubstrateMix).toHaveBeenCalledWith(
      Journal.parseSubstrateMixName("Perlite mix"),
      null,
      Journal.makeSubstrate([{ component: perlite.id, share: Journal.parsePercentage(100) }]),
    );

    await user.click(screen.getByRole("button", { name: "Load saved mix" }));
    const loadSheet = screen.getByRole("dialog", { name: "Load substrate mix" });
    expect(within(loadSheet).getByText("Bark mix")).toBeInTheDocument();
    await user.click(within(loadSheet).getByRole("button", { name: "Load" }));
    await waitFor(() => {
      expect(screen.queryByRole("dialog", { name: "Load substrate mix" })).toBeNull();
    });
    expect(screen.getByRole("combobox", { name: "Component 1" })).toHaveValue(pineBark.id);

    await user.click(screen.getByRole("button", { name: "Load saved mix" }));
    await user.click(screen.getByRole("button", { name: "Delete Bark mix" }));
    expect(onRequestDeleteSubstrateMix).toHaveBeenCalledWith(existingMix);

    await user.click(screen.getByRole("button", { name: "Collapse load mix editor" }));
    await waitFor(() => {
      expect(screen.queryByRole("dialog", { name: "Load substrate mix" })).toBeNull();
    });
  });
});
