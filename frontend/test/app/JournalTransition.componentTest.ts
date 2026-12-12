import { expect, it } from "vitest";
import { displayJournalUpdate } from "../../src/app/JournalTransition";

it("should apply the update inside a view transition when animating", async () => {
  const calls: string[] = [];
  const startViewTransition = (update: () => void) => {
    calls.push("transition");
    update();
    return { updateCallbackDone: Promise.resolve() };
  };
  Object.defineProperty(document, "startViewTransition", {
    configurable: true,
    value: startViewTransition,
  });

  await displayJournalUpdate(true, () => calls.push("update"));

  expect(calls).toEqual(["transition", "update"]);
  Reflect.deleteProperty(document, "startViewTransition");
});
