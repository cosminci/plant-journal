import { render, screen } from "@solidjs/testing-library";
import userEvent from "@testing-library/user-event";
import { expect, it, vi } from "vitest";
import { NestedSheet, createSheetStack } from "../../src/app/NestedSheet";

it("should keep focus in the editor when all controls are disabled", async () => {
  const user = userEvent.setup();
  render(() => (
    <>
      <NestedSheet label="Pending editor" closing={false}>
        <button disabled>Save</button>
      </NestedSheet>
      <button>Outside the editor</button>
    </>
  ));
  const editor = screen.getByRole("dialog", { name: "Pending editor" });
  editor.focus();

  await user.tab();

  expect(editor).toHaveFocus();
});

it.each([
  { from: "Save", keys: "{Tab}", to: "Cancel" },
  { from: "Cancel", keys: "{Tab}", to: "Save" },
  { from: "Cancel", keys: "{Shift>}{Tab}{/Shift}", to: "Save" },
  { from: "Save", keys: "{Shift>}{Tab}{/Shift}", to: "Cancel" },
])("should move focus from $from to $to on $keys without leaving the editor", async (row) => {
  const user = userEvent.setup();
  render(() => (
    <>
      <NestedSheet label="Editor" closing={false}>
        <button>Save</button>
        <button>Cancel</button>
      </NestedSheet>
      <button>Outside the editor</button>
    </>
  ));
  screen.getByRole("button", { name: row.from }).focus();

  await user.keyboard(row.keys);

  expect(screen.getByRole("button", { name: row.to })).toHaveFocus();
});

it("should close the sheet once when asked again while it is closing", async () => {
  vi.useFakeTimers();
  const closes: string[] = [];
  const sheets = createSheetStack(
    () => closes.push("root"),
    () => false,
  );

  sheets.closeRoot();
  sheets.closeRoot();
  await vi.runAllTimersAsync();

  expect(closes).toEqual(["root"]);
  vi.useRealTimers();
});
