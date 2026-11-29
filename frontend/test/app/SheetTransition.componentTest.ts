import { expect, it, vi } from "vitest";
import { waitForSheetTransition } from "../../src/app/SheetTransition";

it("should wait for the full portrait sheet duration before resolving", async () => {
  vi.useFakeTimers();
  const styles = document.documentElement.style;
  styles.setProperty("--sheet-transition-ms", "260");
  const finished = vi.fn();
  try {
    const transition = waitForSheetTransition().then(finished);

    await vi.advanceTimersByTimeAsync(180);
    expect(finished).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(80);
    await transition;

    expect(finished).toHaveBeenCalledOnce();
  } finally {
    styles.removeProperty("--sheet-transition-ms");
    vi.useRealTimers();
  }
});
