import { expect, it } from "vitest";
import { displayJournalUpdate } from "../../src/app/JournalTransition";

it.each([
  { animate: true, transitions: true, expected: ["transition", "update"] },
  { animate: false, transitions: true, expected: ["update"] },
  { animate: true, transitions: false, expected: ["update"] },
])("should animate the update only when asked and supported: %o", async (row) => {
  const calls: string[] = [];
  const transition = (update: () => void) => ({
    updateCallbackDone: Promise.resolve(calls.push("transition")).then(update),
  });
  Object.assign(document, { startViewTransition: row.transitions && transition });

  await displayJournalUpdate(row.animate, () => calls.push("update"));

  expect(calls).toEqual(row.expected);
  Reflect.deleteProperty(document, "startViewTransition");
});
