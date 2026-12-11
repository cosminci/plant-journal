import * as Testing from "@solidjs/testing-library";
import userEvent from "@testing-library/user-event";
import * as Vitest from "vitest";
import { PesticideEditor } from "../../src/app/PesticideEditor";
import { parsePesticideInfo, parsePesticideName, parsePesticideId } from "../../src/domain/Journal";

const neemId = parsePesticideId("00000000-0000-4000-8001-000000000003");
const neem = {
  id: neemId,
  data: {
    name: parsePesticideName("Neem oil"),
    type: "insecticide" as const,
    maybeInfo: parsePesticideInfo("Dilute before use.\nApply weekly."),
  },
  status: "active" as const,
};
const archivedNeem = { ...neem, status: "archived" as const };

Vitest.describe("PesticideEditor", () => {
  Vitest.it("should add a pesticide through constrained and multiline fields", async () => {
    const user = userEvent.setup();
    const onAdd = Vitest.vi
      .fn()
      .mockResolvedValueOnce({ kind: "addFailed", reason: new Error("private") })
      .mockResolvedValueOnce({ kind: "added", entry: neem });
    const onClose = Vitest.vi.fn();
    Testing.render(() => (
      <PesticideEditor
        pesticide={undefined}
        onAdd={onAdd}
        onEdit={() => Promise.resolve({ kind: "edited", entry: neem })}
        onClose={onClose}
      />
    ));

    Vitest.expect(Testing.screen.getAllByRole("heading")).toHaveLength(1);
    Vitest.expect(
      Testing.screen.getByRole("heading", { name: "Add pesticide" }),
    ).toBeInTheDocument();
    await user.click(Testing.screen.getByRole("button", { name: "Save" }));
    Vitest.expect(Testing.screen.getByRole("alert")).toHaveTextContent("Enter a pesticide name.");
    Vitest.expect(Testing.screen.getByRole("combobox", { name: "Type" })).toHaveDisplayValue(
      "Fungicide",
    );
    Vitest.expect(
      Testing.within(Testing.screen.getByRole("combobox", { name: "Type" })).getAllByRole("option"),
    ).toHaveLength(3);

    await user.clear(Testing.screen.getByRole("textbox", { name: "Name" }));
    await user.type(Testing.screen.getByRole("textbox", { name: "Name" }), " Soap ");
    await user.selectOptions(Testing.screen.getByRole("combobox", { name: "Type" }), "insecticide");
    await user.clear(Testing.screen.getByRole("textbox", { name: "Info" }));
    await user.type(
      Testing.screen.getByRole("textbox", { name: "Info" }),
      " Dilute first.\nApply weekly. ",
    );
    await user.click(Testing.screen.getByRole("button", { name: "Save" }));
    Vitest.expect(await Testing.screen.findByRole("alert")).toHaveTextContent(
      "The pesticide could not be saved.",
    );
    await user.click(Testing.screen.getByRole("button", { name: "Save" }));
    await Testing.waitFor(() => {
      Vitest.expect(onClose).toHaveBeenCalledOnce();
    });
    Vitest.expect(onAdd).toHaveBeenLastCalledWith({
      name: parsePesticideName("Soap"),
      type: "insecticide",
      maybeInfo: parsePesticideInfo("Dilute first.\nApply weekly."),
    });
  });

  Vitest.it(
    "should edit a pesticide and distinguish missing entries from save failures",
    async () => {
      const user = userEvent.setup();
      const onEdit = Vitest.vi
        .fn()
        .mockResolvedValueOnce({ kind: "pesticideMissing" })
        .mockResolvedValueOnce({ kind: "editFailed", reason: new Error("private") })
        .mockResolvedValueOnce({ kind: "edited", entry: neem });
      const onClose = Vitest.vi.fn();
      Testing.render(() => (
        <PesticideEditor
          pesticide={neem}
          onAdd={() => Promise.resolve({ kind: "added", entry: neem })}
          onEdit={onEdit}
          onClose={onClose}
        />
      ));

      const name = Testing.screen.getByRole("textbox", { name: "Name" });
      await user.clear(name);
      await user.type(name, " ");
      await user.click(Testing.screen.getByRole("button", { name: "Save" }));
      Vitest.expect(Testing.screen.getByRole("alert")).toHaveTextContent("Enter a pesticide name.");

      await user.clear(name);
      await user.type(name, " Neem concentrate ");
      await user.selectOptions(Testing.screen.getByRole("combobox", { name: "Type" }), "treatment");
      await user.click(Testing.screen.getByRole("button", { name: "Save" }));
      Vitest.expect(await Testing.screen.findByRole("alert")).toHaveTextContent(
        "This pesticide no longer exists.",
      );
      await user.click(Testing.screen.getByRole("button", { name: "Save" }));
      await Testing.waitFor(() => {
        Vitest.expect(Testing.screen.getByRole("alert")).toHaveTextContent(
          "The pesticide could not be saved.",
        );
      });
      await user.clear(Testing.screen.getByRole("textbox", { name: "Info" }));
      await user.type(Testing.screen.getByRole("textbox", { name: "Info" }), " Use weekly. ");
      await user.click(Testing.screen.getByRole("button", { name: "Save" }));
      await Testing.waitFor(() => {
        Vitest.expect(onClose).toHaveBeenCalledOnce();
      });
      Vitest.expect(onEdit).toHaveBeenLastCalledWith(neemId, {
        name: parsePesticideName("Neem concentrate"),
        type: "treatment",
        maybeInfo: parsePesticideInfo("Use weekly."),
      });
    },
  );

  Vitest.it(
    "should reject saving an edit rejected because the pesticide became archived",
    async () => {
      const user = userEvent.setup();
      const onEdit = Vitest.vi.fn().mockResolvedValueOnce({ kind: "pesticideArchived" });
      Testing.render(() => (
        <PesticideEditor
          pesticide={neem}
          onAdd={() => Promise.resolve({ kind: "added", entry: neem })}
          onEdit={onEdit}
          onClose={Vitest.vi.fn()}
        />
      ));

      await user.click(Testing.screen.getByRole("button", { name: "Save" }));

      Vitest.expect(await Testing.screen.findByRole("alert")).toHaveTextContent(
        "This pesticide is archived and can no longer be edited.",
      );
    },
  );

  Vitest.it(
    "should offer an archive action beside save for an active existing pesticide",
    async () => {
      const user = userEvent.setup();
      const onArchive = { controlId: "archive-pesticide-1", onClick: Vitest.vi.fn() };
      Testing.render(() => (
        <PesticideEditor
          pesticide={neem}
          onAdd={() => Promise.resolve({ kind: "added", entry: neem })}
          onEdit={() => Promise.resolve({ kind: "edited", entry: neem })}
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
    "should show an archived pesticide's status with no save or archive action and disabled fields",
    () => {
      Testing.render(() => (
        <PesticideEditor
          pesticide={archivedNeem}
          onAdd={() => Promise.resolve({ kind: "added", entry: neem })}
          onEdit={() => Promise.resolve({ kind: "edited", entry: neem })}
          onArchive={{ controlId: "archive-pesticide-1", onClick: Vitest.vi.fn() }}
          onClose={Vitest.vi.fn()}
        />
      ));

      Vitest.expect(Testing.screen.getByText("Archived")).toBeInTheDocument();
      Vitest.expect(Testing.screen.queryByRole("button", { name: "Save" })).not.toBeInTheDocument();
      Vitest.expect(
        Testing.screen.queryByRole("button", { name: "Archive" }),
      ).not.toBeInTheDocument();
      Vitest.expect(Testing.screen.getByRole("textbox", { name: "Name" })).toBeDisabled();
      Vitest.expect(Testing.screen.getByRole("combobox", { name: "Type" })).toBeDisabled();
      Vitest.expect(Testing.screen.getByRole("textbox", { name: "Info" })).toBeDisabled();
    },
  );

  Vitest.it("should prevent another save while a save is in progress", async () => {
    const user = userEvent.setup();
    let finishSaving!: (result: { kind: "added"; entry: typeof neem }) => void;
    const saving = new Promise<{ kind: "added"; entry: typeof neem }>((resolve) => {
      finishSaving = resolve;
    });
    const onAdd = Vitest.vi.fn(() => saving);
    const onClose = Vitest.vi.fn();
    Testing.render(() => (
      <PesticideEditor
        pesticide={undefined}
        onAdd={onAdd}
        onEdit={() => Promise.resolve({ kind: "edited", entry: neem })}
        onClose={onClose}
      />
    ));

    await user.clear(Testing.screen.getByRole("textbox", { name: "Name" }));
    await user.type(Testing.screen.getByRole("textbox", { name: "Name" }), "Soap");
    await user.click(Testing.screen.getByRole("button", { name: "Save" }));
    const savingButton = Testing.screen.getByRole("button", { name: "Saving…" });
    Vitest.expect(savingButton).toBeDisabled();
    await user.click(savingButton);
    Vitest.expect(onAdd).toHaveBeenCalledOnce();

    finishSaving({ kind: "added", entry: neem });
    await Testing.waitFor(() => {
      Vitest.expect(onClose).toHaveBeenCalledOnce();
    });
  });

  Vitest.it("should collapse without saving", async () => {
    const user = userEvent.setup();
    const onClose = Vitest.vi.fn();
    Testing.render(() => (
      <PesticideEditor
        pesticide={neem}
        onAdd={() => Promise.resolve({ kind: "added", entry: neem })}
        onEdit={() => Promise.resolve({ kind: "edited", entry: neem })}
        onClose={onClose}
      />
    ));

    await user.click(Testing.screen.getByRole("button", { name: "Collapse pesticide editor" }));
    Vitest.expect(onClose).toHaveBeenCalledOnce();
  });
});
