import { render, screen } from "@solidjs/testing-library";
import userEvent from "@testing-library/user-event";
import { expect, it } from "vitest";
import { NestedSheet } from "../../src/app/NestedSheet";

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
