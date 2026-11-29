import * as Testing from "@solidjs/testing-library";
import userEvent from "@testing-library/user-event";
import * as Vitest from "vitest";
import { SaveSubstrateMixSheet } from "../../src/app/SaveSubstrateMixSheet";
import * as Journal from "../../src/domain/Journal";

const mix: Journal.SubstrateMix = {
  id: Journal.parseSubstrateMixId("00000000-0000-4000-8000-000000000009"),
  name: Journal.parseSubstrateMixName("Standard mix"),
  maybeNotes: null,
  substrate: Journal.makeSubstrate([
    {
      component: Journal.parseSubstrateComponentId("00000000-0000-4000-8000-000000000003"),
      share: Journal.parsePercentage(100),
    },
  ]),
};

Vitest.describe("SaveSubstrateMixSheet", () => {
  Vitest.it("should focus the panel on mount and reject a blank name", async () => {
    const user = userEvent.setup();
    const onSave = Vitest.vi.fn();
    Testing.render(() => <SaveSubstrateMixSheet onSave={onSave} onClose={() => undefined} />);

    Vitest.expect(Testing.screen.getByRole("region", { name: "Save substrate mix" })).toHaveFocus();
    await user.click(Testing.screen.getByRole("button", { name: "Save" }));
    Vitest.expect(Testing.screen.getByRole("alert")).toHaveTextContent(
      "Enter a name for this mix.",
    );
    Vitest.expect(onSave).not.toHaveBeenCalled();
  });

  Vitest.it(
    "should save with trimmed name and notes, then close; sends null notes when blank",
    async () => {
      const user = userEvent.setup();
      const onSave = Vitest.vi.fn().mockResolvedValue({ kind: "added", entry: mix });
      const onClose = Vitest.vi.fn();
      Testing.render(() => <SaveSubstrateMixSheet onSave={onSave} onClose={onClose} />);

      await user.clear(Testing.screen.getByRole("textbox", { name: "Name" }));
      await user.type(Testing.screen.getByRole("textbox", { name: "Name" }), " Standard mix ");
      await user.clear(Testing.screen.getByRole("textbox", { name: "Notes" }));
      await user.type(
        Testing.screen.getByRole("textbox", { name: "Notes" }),
        " Works well for aroids ",
      );
      await user.click(Testing.screen.getByRole("button", { name: "Save" }));

      await Testing.waitFor(() => {
        Vitest.expect(onClose).toHaveBeenCalledOnce();
      });
      Vitest.expect(onSave).toHaveBeenCalledWith(
        Journal.parseSubstrateMixName("Standard mix"),
        Journal.parseSubstrateMixNotes("Works well for aroids"),
      );
      Testing.cleanup();

      // Blank Notes → null
      const onSave2 = Vitest.vi.fn().mockResolvedValue({ kind: "added", entry: mix });
      Testing.render(() => <SaveSubstrateMixSheet onSave={onSave2} onClose={() => undefined} />);
      await user.clear(Testing.screen.getByRole("textbox", { name: "Name" }));
      await user.type(Testing.screen.getByRole("textbox", { name: "Name" }), "Standard mix");
      await user.click(Testing.screen.getByRole("button", { name: "Save" }));
      await Testing.waitFor(() => {
        Vitest.expect(onSave2).toHaveBeenCalledWith(
          Journal.parseSubstrateMixName("Standard mix"),
          null,
        );
      });
    },
  );

  Vitest.it.each([
    {
      result: { kind: "duplicateSubstrate" as const },
      expected: "A mix with these exact components and shares is already saved.",
    },
    {
      result: { kind: "addFailed" as const, reason: new Error("offline") },
      expected: "The mix could not be saved.",
    },
  ])("should show $result.kind error without closing", async ({ result, expected }) => {
    const user = userEvent.setup();
    const onSave = Vitest.vi.fn().mockResolvedValue(result);
    const onClose = Vitest.vi.fn();
    Testing.render(() => <SaveSubstrateMixSheet onSave={onSave} onClose={onClose} />);

    await user.clear(Testing.screen.getByRole("textbox", { name: "Name" }));
    await user.type(Testing.screen.getByRole("textbox", { name: "Name" }), "Standard mix");
    await user.click(Testing.screen.getByRole("button", { name: "Save" }));

    Vitest.expect(await Testing.screen.findByRole("alert")).toHaveTextContent(expected);
    Vitest.expect(onClose).not.toHaveBeenCalled();
  });

  Vitest.it("should prevent another save while a save is in progress", async () => {
    const user = userEvent.setup();
    let finishSaving!: (result: Journal.AddSubstrateMixResult) => void;
    const saving = new Promise<Journal.AddSubstrateMixResult>((resolve) => {
      finishSaving = resolve;
    });
    const onSave = Vitest.vi.fn(() => saving);
    const onClose = Vitest.vi.fn();
    Testing.render(() => <SaveSubstrateMixSheet onSave={onSave} onClose={onClose} />);

    await user.clear(Testing.screen.getByRole("textbox", { name: "Name" }));
    await user.type(Testing.screen.getByRole("textbox", { name: "Name" }), "Standard mix");
    await user.click(Testing.screen.getByRole("button", { name: "Save" }));
    const savingButton = Testing.screen.getByRole("button", { name: "Saving…" });
    Vitest.expect(savingButton).toBeDisabled();
    await user.click(savingButton);
    Vitest.expect(onSave).toHaveBeenCalledOnce();

    finishSaving({ kind: "added", entry: mix });
    await Testing.waitFor(() => {
      Vitest.expect(onClose).toHaveBeenCalledOnce();
    });
  });

  Vitest.it("should collapse without saving", async () => {
    const user = userEvent.setup();
    const onClose = Vitest.vi.fn();
    Testing.render(() => (
      <SaveSubstrateMixSheet
        onSave={() => Promise.resolve({ kind: "addFailed", reason: new Error("offline") })}
        onClose={onClose}
      />
    ));

    await user.click(Testing.screen.getByRole("button", { name: "Collapse save mix editor" }));
    Vitest.expect(onClose).toHaveBeenCalledOnce();
  });
});
