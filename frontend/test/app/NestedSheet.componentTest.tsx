import { fireEvent, render, screen } from "@solidjs/testing-library";
import { expect, it } from "vitest";
import { NestedSheet } from "../../src/app/NestedSheet";

it("should keep focus in the editor when all controls are disabled", () => {
  render(() => (
    <NestedSheet label="Pending editor" closing={false}>
      <button disabled>Save</button>
    </NestedSheet>
  ));
  const editor = screen.getByRole("dialog", { name: "Pending editor" });
  editor.focus();

  const escaped = fireEvent.keyDown(editor, { key: "Tab" });

  expect(escaped).toBe(false);
  expect(editor).toHaveFocus();
});
