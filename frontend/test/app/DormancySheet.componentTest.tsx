import { render, screen, waitFor, within } from "@solidjs/testing-library";
import userEvent from "@testing-library/user-event";
import { createSignal } from "solid-js";
import { describe, expect, it } from "vitest";
import { DormancySheet } from "../../src/app/DormancySheet";
import * as Journal from "../../src/domain/Journal";

describe("DormancySheet", () => {
  it.each([
    {
      transition: "Start dormancy",
      endedAt: Journal.parseCalendarDate("2026-03-02"),
      kind: "start",
    },
    { transition: "End dormancy", endedAt: null, kind: "end" },
  ] as const)(
    "should save $kind only after the $transition confirmation",
    async ({ transition, endedAt, kind }) => {
      const user = userEvent.setup();
      const calls: Calls = { confirming: [], saves: [], closes: 0 };
      const winter = {
        id: Journal.parseDormancyPeriodId("winter"),
        startedAt: Journal.parseCalendarDate("2026-03-01"),
        endedAt,
      };
      buildDormancySheet(calls, [winter], { kind: "edited", periods: [] });

      await user.click(screen.getByRole("button", { name: transition }));
      const confirmation = screen.getByRole("alertdialog", { name: transition });
      const savesBeforeConfirm = [...calls.saves];
      await user.click(within(confirmation).getByRole("button", { name: transition }));

      expect(savesBeforeConfirm).toEqual([]);
      await waitFor(() => {
        expect(screen.queryByRole("alertdialog")).not.toBeInTheDocument();
      });
      expect(calls).toEqual({ confirming: [true, false], saves: [{ kind }], closes: 0 });
    },
  );

  it("should show the ongoing period then the newest nine by end date", () => {
    const calls: Calls = { confirming: [], saves: [], closes: 0 };
    const ongoing = {
      id: Journal.parseDormancyPeriodId("ongoing"),
      startedAt: Journal.parseCalendarDate("2025-12-01"),
      endedAt: null,
    };
    const closed = Array.from({ length: 11 }, (_, index) => {
      const month = String(index + 1).padStart(2, "0");
      return {
        id: Journal.parseDormancyPeriodId(`period-${month}`),
        startedAt: Journal.parseCalendarDate(`2025-${month}-01`),
        endedAt: Journal.parseCalendarDate(`2025-${month}-02`),
      };
    });

    buildDormancySheet(calls, [...closed, ongoing], { kind: "edited", periods: [] });

    const rows = screen.getAllByRole("listitem");
    const starts = screen.getAllByLabelText<HTMLInputElement>("Start", { exact: true });
    const ends = screen.getAllByLabelText<HTMLInputElement>("End", { exact: true });
    expect(rows).toHaveLength(10);
    expect(rows[0]).toHaveTextContent("Ongoing");
    expect(starts.map((start) => start.value)).toEqual([
      "2025-12-01",
      "2025-11-01",
      "2025-10-01",
      "2025-09-01",
      "2025-08-01",
      "2025-07-01",
      "2025-06-01",
      "2025-05-01",
      "2025-04-01",
      "2025-03-01",
    ]);
    expect(ends.map((end) => end.value)).toEqual([
      "2025-11-02",
      "2025-10-02",
      "2025-09-02",
      "2025-08-02",
      "2025-07-02",
      "2025-06-02",
      "2025-05-02",
      "2025-04-02",
      "2025-03-02",
    ]);
  });

  it("should save every changed date in one correction and then close", async () => {
    const user = userEvent.setup();
    const calls: Calls = { confirming: [], saves: [], closes: 0 };
    const spring = {
      id: Journal.parseDormancyPeriodId("spring"),
      startedAt: Journal.parseCalendarDate("2025-03-01"),
      endedAt: Journal.parseCalendarDate("2025-03-02"),
    };
    const summer = {
      id: Journal.parseDormancyPeriodId("summer"),
      startedAt: Journal.parseCalendarDate("2025-06-01"),
      endedAt: Journal.parseCalendarDate("2025-06-02"),
    };
    const autumn = {
      id: Journal.parseDormancyPeriodId("autumn"),
      startedAt: Journal.parseCalendarDate("2025-09-01"),
      endedAt: Journal.parseCalendarDate("2025-09-02"),
    };
    buildDormancySheet(calls, [spring, summer, autumn], { kind: "edited", periods: [] });
    const [autumnStart, summerStart, springStart] = screen.getAllByLabelText("Start", {
      exact: true,
    });
    const [, , springEnd] = screen.getAllByLabelText("End", { exact: true });
    if (!autumnStart || !summerStart || !springStart || !springEnd)
      throw new Error("Expected three editable periods");

    await user.clear(autumnStart);
    await user.type(autumnStart, "2025-08-31");
    await user.clear(summerStart);
    await user.type(summerStart, "2025-05-31");
    await user.clear(summerStart);
    await user.type(summerStart, "2025-06-01");
    await user.clear(springEnd);
    await user.type(springEnd, "2025-03-03");
    await user.click(screen.getByRole("button", { name: "Save" }));

    await waitFor(() => {
      expect(calls.closes).toBe(1);
    });
    expect(calls).toEqual({
      confirming: [],
      saves: [
        {
          kind: "correctDates",
          periods: [
            { ...autumn, startedAt: "2025-08-31" },
            { ...spring, endedAt: "2025-03-03" },
          ],
        },
      ],
      closes: 1,
    });
  });

  it("should close without saving when edited dates end up unchanged", async () => {
    const user = userEvent.setup();
    const calls: Calls = { confirming: [], saves: [], closes: 0 };
    const winter = {
      id: Journal.parseDormancyPeriodId("winter"),
      startedAt: Journal.parseCalendarDate("2025-01-01"),
      endedAt: Journal.parseCalendarDate("2025-02-01"),
    };
    buildDormancySheet(calls, [winter], { kind: "edited", periods: [] });
    const start = screen.getByLabelText("Start", { exact: true });

    await user.clear(start);
    await user.type(start, "2025-01-05");
    await user.clear(start);
    await user.type(start, "2025-01-01");
    await user.click(screen.getByRole("button", { name: "Save" }));

    expect(calls).toEqual({ confirming: [], saves: [], closes: 1 });
  });

  it.each(["Cancel", "Collapse dormancy editor"])(
    "should discard edited dates when %s is pressed",
    async (control) => {
      const user = userEvent.setup();
      const calls: Calls = { confirming: [], saves: [], closes: 0 };
      const winter = {
        id: Journal.parseDormancyPeriodId("winter"),
        startedAt: Journal.parseCalendarDate("2025-01-01"),
        endedAt: Journal.parseCalendarDate("2025-02-01"),
      };
      buildDormancySheet(calls, [winter], { kind: "edited", periods: [] });
      const start = screen.getByLabelText("Start", { exact: true });
      await user.clear(start);
      await user.type(start, "2025-01-05");

      await user.click(screen.getByRole("button", { name: control }));

      expect(calls).toEqual({ confirming: [], saves: [], closes: 1 });
    },
  );

  it("should keep an invalid date in the editor and not save it", async () => {
    const user = userEvent.setup();
    const calls: Calls = { confirming: [], saves: [], closes: 0 };
    const winter = {
      id: Journal.parseDormancyPeriodId("winter"),
      startedAt: Journal.parseCalendarDate("2026-03-01"),
      endedAt: null,
    };
    buildDormancySheet(calls, [winter], { kind: "edited", periods: [] });
    const start = screen.getByLabelText("Start", { exact: true });

    await user.clear(start);
    await user.type(start, "10000-01-01");
    await user.click(screen.getByRole("button", { name: "Save" }));

    expect(screen.getByRole("alert")).toHaveTextContent("Enter a valid date.");
    expect(start).toHaveValue("10000-01-01");
    expect(calls).toEqual({ confirming: [], saves: [], closes: 0 });
  });

  it.each([
    { kind: "invalid", message: "Dates must be in order and cannot be in the future." },
    { kind: "plantMissing", message: "This plant no longer exists." },
    { kind: "editFailed", reason: new Error("offline"), message: "Dormancy could not be saved." },
  ] as const)(
    "should keep the correction open and explain the $kind result",
    async ({ message, ...rejection }) => {
      const user = userEvent.setup();
      const calls: Calls = { confirming: [], saves: [], closes: 0 };
      const winter = {
        id: Journal.parseDormancyPeriodId("winter"),
        startedAt: Journal.parseCalendarDate("2026-01-01"),
        endedAt: Journal.parseCalendarDate("2026-02-01"),
      };
      buildDormancySheet(calls, [winter], rejection);
      const end = screen.getByLabelText("End", { exact: true });

      await user.clear(end);
      await user.type(end, "2025-12-01");
      await user.click(screen.getByRole("button", { name: "Save" }));

      expect(await screen.findByRole("alert")).toHaveTextContent(message);
      expect(end).toHaveValue("2025-12-01");
      expect(calls).toEqual({
        confirming: [],
        saves: [{ kind: "correctDates", periods: [{ ...winter, endedAt: "2025-12-01" }] }],
        closes: 0,
      });
    },
  );

  it("should keep the confirmation open and explain a rejected transition", async () => {
    const user = userEvent.setup();
    const calls: Calls = { confirming: [], saves: [], closes: 0 };
    buildDormancySheet(calls, [], { kind: "invalid" });

    await user.click(screen.getByRole("button", { name: "Start dormancy" }));
    const confirmation = screen.getByRole("alertdialog", { name: "Start dormancy" });
    await user.click(within(confirmation).getByRole("button", { name: "Start dormancy" }));

    expect(await within(confirmation).findByRole("alert")).toHaveTextContent(
      "Dormancy could not be changed.",
    );
    expect(calls).toEqual({ confirming: [true], saves: [{ kind: "start" }], closes: 0 });
  });

  it("should return focus to the transition button when the confirmation is cancelled", async () => {
    const user = userEvent.setup();
    const calls: Calls = { confirming: [], saves: [], closes: 0 };
    buildDormancySheet(calls, [], { kind: "edited", periods: [] });
    const transition = screen.getByRole("button", { name: "Start dormancy" });

    await user.click(transition);
    await user.click(
      within(screen.getByRole("alertdialog")).getByRole("button", { name: "Cancel" }),
    );

    await waitFor(() => {
      expect(transition).toHaveFocus();
    });
    expect(screen.queryByRole("alertdialog")).not.toBeInTheDocument();
    expect(calls).toEqual({ confirming: [true, false], saves: [], closes: 0 });
  });

  it("should open focused with nothing to save when there is no history", () => {
    const calls: Calls = { confirming: [], saves: [], closes: 0 };

    buildDormancySheet(calls, [], { kind: "edited", periods: [] });

    expect(screen.getByRole("heading", { name: "Dormancy" }).closest("section")).toHaveFocus();
    expect(screen.getByText("No dormancy periods yet.")).toBeVisible();
    expect(screen.getByRole("button", { name: "Save" })).toBeDisabled();
  });

  it("should lock every control while a save is pending", () => {
    const calls: Calls = { confirming: [], saves: [], closes: 0 };
    const winter = {
      id: Journal.parseDormancyPeriodId("winter"),
      startedAt: Journal.parseCalendarDate("2026-03-01"),
      endedAt: null,
    };

    buildDormancySheet(calls, [winter], { kind: "edited", periods: [] }, true);

    for (const name of ["Collapse dormancy editor", "End dormancy", "Cancel", "Saving…"])
      expect(screen.getByRole("button", { name })).toBeDisabled();
    expect(screen.getByLabelText("Start", { exact: true })).toBeDisabled();
  });

  it("should keep an edited old period listed when a newer period starts", async () => {
    const user = userEvent.setup();
    const calls: Calls = { confirming: [], saves: [], closes: 0 };
    const closed = Array.from({ length: 10 }, (_, index) => {
      const month = String(index + 1).padStart(2, "0");
      return {
        id: Journal.parseDormancyPeriodId(`period-${month}`),
        startedAt: Journal.parseCalendarDate(`2025-${month}-01`),
        endedAt: Journal.parseCalendarDate(`2025-${month}-02`),
      };
    });
    const started = {
      id: Journal.parseDormancyPeriodId("started"),
      startedAt: Journal.parseCalendarDate("2026-01-01"),
      endedAt: null,
    };
    const setPeriods = buildDormancySheet(calls, closed, { kind: "edited", periods: [] });
    const oldestEnd = screen.getAllByLabelText("End", { exact: true }).at(-1);
    if (oldestEnd === undefined) throw new Error("Expected an editable oldest period");

    await user.clear(oldestEnd);
    await user.type(oldestEnd, "2025-01-03");
    setPeriods([...closed, started]);
    await user.click(screen.getByRole("button", { name: "Save" }));

    expect(screen.getAllByRole("listitem")).toHaveLength(10);
    expect(screen.getAllByLabelText("End", { exact: true }).at(-1)).toHaveValue("2025-01-03");
    await waitFor(() => {
      expect(calls.closes).toBe(1);
    });
    expect(calls.saves).toEqual([
      { kind: "correctDates", periods: [{ ...closed[0], endedAt: "2025-01-03" }] },
    ]);
  });
});

interface Calls {
  readonly confirming: boolean[];
  readonly saves: Journal.DormancyEdit[];
  closes: number;
}

const buildDormancySheet = (
  calls: Calls,
  periods: readonly Journal.DormancyPeriod[],
  saveResult: Journal.EditDormancyResult,
  pending = false,
) => {
  const [currentPeriods, setPeriods] = createSignal(periods);
  render(() => (
    <DormancySheet
      periods={currentPeriods()}
      pending={pending}
      onConfirming={(confirming) => {
        calls.confirming.push(confirming);
      }}
      onSave={(edit) => {
        calls.saves.push(edit);
        return Promise.resolve(saveResult);
      }}
      onClose={() => {
        calls.closes += 1;
      }}
    />
  ));
  return setPeriods;
};
