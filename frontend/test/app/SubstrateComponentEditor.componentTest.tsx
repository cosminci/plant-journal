import * as Testing from "@solidjs/testing-library";
import userEvent from "@testing-library/user-event";
import * as Vitest from "vitest";
import { SubstrateComponentEditor } from "../../src/app/SubstrateComponentEditor";
import {
  parseSubstrateComponentInfo,
  parseSubstrateComponentName,
  parseSubstrateComponentId,
} from "../../src/domain/Journal";

const perliteId = parseSubstrateComponentId("00000000-0000-4000-8000-000000000003");
const perlite = {
  id: perliteId,
  data: {
    name: parseSubstrateComponentName("Perlite"),
    maybeInfo: parseSubstrateComponentInfo("Improves drainage.\nUse up to 30%."),
  },
  status: "active" as const,
};
const archivedPerlite = { ...perlite, status: "archived" as const };

Vitest.describe("SubstrateComponentEditor", () => {
  Vitest.it("should add a component with multiline information", async () => {
    const user = userEvent.setup();
    const onAdd = Vitest.vi
      .fn()
      .mockResolvedValueOnce({ kind: "addFailed", reason: new Error("private") })
      .mockResolvedValueOnce({ kind: "added", entry: perlite });
    const onClose = Vitest.vi.fn();
    Testing.render(() => (
      <SubstrateComponentEditor
        component={undefined}
        onAdd={onAdd}
        onEdit={() => Promise.resolve({ kind: "edited", entry: perlite })}
        onClose={onClose}
      />
    ));

    Vitest.expect(Testing.screen.getAllByRole("heading")).toHaveLength(1);
    Vitest.expect(
      Testing.screen.getByRole("heading", { name: "Add substrate component" }),
    ).toBeInTheDocument();
    await user.click(Testing.screen.getByRole("button", { name: "Save" }));
    Vitest.expect(Testing.screen.getByRole("alert")).toHaveTextContent("Enter a component name.");
    await user.clear(Testing.screen.getByRole("textbox", { name: "Name" }));
    await user.type(Testing.screen.getByRole("textbox", { name: "Name" }), " Pumice ");
    await user.clear(Testing.screen.getByRole("textbox", { name: "Info" }));
    await user.type(
      Testing.screen.getByRole("textbox", { name: "Info" }),
      " Lightweight.\nRinse first. ",
    );
    await user.click(Testing.screen.getByRole("button", { name: "Save" }));
    Vitest.expect(await Testing.screen.findByRole("alert")).toHaveTextContent(
      "The substrate component could not be saved.",
    );
    await user.click(Testing.screen.getByRole("button", { name: "Save" }));
    await Testing.waitFor(() => {
      Vitest.expect(onClose).toHaveBeenCalledOnce();
    });
    Vitest.expect(onAdd).toHaveBeenLastCalledWith({
      name: parseSubstrateComponentName("Pumice"),
      maybeInfo: parseSubstrateComponentInfo("Lightweight.\nRinse first."),
    });
  });

  Vitest.it(
    "should edit a component and distinguish missing entries from save failures",
    async () => {
      const user = userEvent.setup();
      const onEdit = Vitest.vi
        .fn()
        .mockResolvedValueOnce({ kind: "componentMissing" })
        .mockResolvedValueOnce({ kind: "editFailed", reason: new Error("private") })
        .mockResolvedValueOnce({ kind: "edited", entry: perlite });
      const onClose = Vitest.vi.fn();
      Testing.render(() => (
        <SubstrateComponentEditor
          component={perlite}
          onAdd={() => Promise.resolve({ kind: "added", entry: perlite })}
          onEdit={onEdit}
          onClose={onClose}
        />
      ));

      const name = Testing.screen.getByRole("textbox", { name: "Name" });
      await user.clear(name);
      await user.type(name, " ");
      await user.click(Testing.screen.getByRole("button", { name: "Save" }));
      Vitest.expect(Testing.screen.getByRole("alert")).toHaveTextContent("Enter a component name.");
      await user.clear(name);
      await user.type(name, " Fine perlite ");
      await user.click(Testing.screen.getByRole("button", { name: "Save" }));
      Vitest.expect(await Testing.screen.findByRole("alert")).toHaveTextContent(
        "This substrate component no longer exists.",
      );
      await user.click(Testing.screen.getByRole("button", { name: "Save" }));
      await Testing.waitFor(() => {
        Vitest.expect(Testing.screen.getByRole("alert")).toHaveTextContent(
          "The substrate component could not be saved.",
        );
      });
      await user.clear(Testing.screen.getByRole("textbox", { name: "Info" }));
      await user.type(Testing.screen.getByRole("textbox", { name: "Info" }), " Small grain. ");
      await user.click(Testing.screen.getByRole("button", { name: "Save" }));
      await Testing.waitFor(() => {
        Vitest.expect(onClose).toHaveBeenCalledOnce();
      });
      Vitest.expect(onEdit).toHaveBeenLastCalledWith(perliteId, {
        name: parseSubstrateComponentName("Fine perlite"),
        maybeInfo: parseSubstrateComponentInfo("Small grain."),
      });
    },
  );

  Vitest.it(
    "should reject saving an edit rejected because the component became archived",
    async () => {
      const user = userEvent.setup();
      const onEdit = Vitest.vi.fn().mockResolvedValueOnce({ kind: "componentArchived" });
      Testing.render(() => (
        <SubstrateComponentEditor
          component={perlite}
          onAdd={() => Promise.resolve({ kind: "added", entry: perlite })}
          onEdit={onEdit}
          onClose={Vitest.vi.fn()}
        />
      ));

      await user.click(Testing.screen.getByRole("button", { name: "Save" }));

      Vitest.expect(await Testing.screen.findByRole("alert")).toHaveTextContent(
        "This substrate component is archived and can no longer be edited.",
      );
    },
  );

  Vitest.it(
    "should offer an archive action beside save for an active existing component",
    async () => {
      const user = userEvent.setup();
      const onArchive = { controlId: "archive-substrate-component-1", onClick: Vitest.vi.fn() };
      Testing.render(() => (
        <SubstrateComponentEditor
          component={perlite}
          onAdd={() => Promise.resolve({ kind: "added", entry: perlite })}
          onEdit={() => Promise.resolve({ kind: "edited", entry: perlite })}
          onArchive={onArchive}
          onClose={Vitest.vi.fn()}
        />
      ));

      const archiveButton = Testing.screen.getByRole("button", { name: "Archive" });
      const saveButton = Testing.screen.getByRole("button", { name: "Save" });
      await user.click(archiveButton);

      Vitest.expect(
        archiveButton.compareDocumentPosition(saveButton) & Node.DOCUMENT_POSITION_FOLLOWING,
      ).toBeTruthy();
      Vitest.expect(onArchive.onClick).toHaveBeenCalledOnce();
    },
  );

  Vitest.it(
    "should show an archived component's status with no save or archive action and disabled fields",
    () => {
      Testing.render(() => (
        <SubstrateComponentEditor
          component={archivedPerlite}
          onAdd={() => Promise.resolve({ kind: "added", entry: perlite })}
          onEdit={() => Promise.resolve({ kind: "edited", entry: perlite })}
          onArchive={{ controlId: "archive-substrate-component-1", onClick: Vitest.vi.fn() }}
          onClose={Vitest.vi.fn()}
        />
      ));

      Vitest.expect(Testing.screen.getByText("Archived")).toBeInTheDocument();
      Vitest.expect(Testing.screen.queryByRole("button", { name: "Save" })).not.toBeInTheDocument();
      Vitest.expect(
        Testing.screen.queryByRole("button", { name: "Archive" }),
      ).not.toBeInTheDocument();
      Vitest.expect(Testing.screen.getByRole("textbox", { name: "Name" })).toBeDisabled();
      Vitest.expect(Testing.screen.getByRole("textbox", { name: "Info" })).toBeDisabled();
    },
  );

  Vitest.it("should prevent another save while a save is in progress", async () => {
    const user = userEvent.setup();
    let finishSaving!: (result: { kind: "added"; entry: typeof perlite }) => void;
    const saving = new Promise<{ kind: "added"; entry: typeof perlite }>((resolve) => {
      finishSaving = resolve;
    });
    const onAdd = Vitest.vi.fn(() => saving);
    const onClose = Vitest.vi.fn();
    Testing.render(() => (
      <SubstrateComponentEditor
        component={undefined}
        onAdd={onAdd}
        onEdit={() => Promise.resolve({ kind: "edited", entry: perlite })}
        onClose={onClose}
      />
    ));

    await user.clear(Testing.screen.getByRole("textbox", { name: "Name" }));
    await user.type(Testing.screen.getByRole("textbox", { name: "Name" }), "Pumice");
    await user.click(Testing.screen.getByRole("button", { name: "Save" }));
    const savingButton = Testing.screen.getByRole("button", { name: "Saving…" });
    Vitest.expect(savingButton).toBeDisabled();
    await user.click(savingButton);
    Vitest.expect(onAdd).toHaveBeenCalledOnce();

    finishSaving({ kind: "added", entry: perlite });
    await Testing.waitFor(() => {
      Vitest.expect(onClose).toHaveBeenCalledOnce();
    });
  });

  Vitest.it("should collapse without saving", async () => {
    const user = userEvent.setup();
    const onClose = Vitest.vi.fn();
    Testing.render(() => (
      <SubstrateComponentEditor
        component={perlite}
        onAdd={() => Promise.resolve({ kind: "added", entry: perlite })}
        onEdit={() => Promise.resolve({ kind: "edited", entry: perlite })}
        onClose={onClose}
      />
    ));

    await user.click(Testing.screen.getByRole("button", { name: "Collapse substrate editor" }));
    Vitest.expect(onClose).toHaveBeenCalledOnce();
  });
});
