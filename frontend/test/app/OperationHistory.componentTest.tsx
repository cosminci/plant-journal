import * as Testing from "@solidjs/testing-library";
import userEvent from "@testing-library/user-event";
import * as Vitest from "vitest";
import { createSignal } from "solid-js";
import { OperationHistory, type OperationHistoryChange } from "../../src/app/OperationHistory";
import { buildEditOperationControlId } from "../../src/app/ControlIds";
import * as Journal from "../../src/domain/Journal";

const recent: Journal.Operation = {
  id: Journal.parseOperationId("o4"),
  plant: Journal.parsePlantId("p1"),
  date: Journal.parseInstant("2026-04-04T00:00:00Z"),
  details: {
    kind: "care",
    actions: new Set(["watered"]),
    pesticides: new Set(),
    moisture: "wet",
    maybeNote: null,
  },
};
const firstOlder: Journal.Operation = {
  id: Journal.parseOperationId("o3"),
  plant: Journal.parsePlantId("p1"),
  date: Journal.parseInstant("2026-03-03T00:00:00Z"),
  details: {
    kind: "care",
    actions: new Set(["watered"]),
    pesticides: new Set(),
    moisture: "moderatePlus",
    maybeNote: null,
  },
};
const older: readonly Journal.Operation[] = [
  firstOlder,
  {
    id: Journal.parseOperationId("o2"),
    plant: Journal.parsePlantId("p1"),
    date: Journal.parseInstant("2026-03-03T00:00:00Z"),
    details: {
      kind: "care",
      actions: new Set(["watered"]),
      pesticides: new Set(),
      moisture: "dry",
      maybeNote: Journal.parseNote("Long note"),
    },
  },
];

Vitest.describe("operation history", () => {
  Vitest.afterEach(() => {
    Vitest.vi.unstubAllGlobals();
  });

  Vitest.it("should disclose, page, edit, and collapse operation history", async () => {
    const user = userEvent.setup();
    const windows: Journal.OperationWindow[] = [];
    const editedOperations: Journal.Operation[] = [];
    const [operationChange, setOperationChange] = createSignal<OperationHistoryChange>();
    const getOperations = Vitest.vi.fn((window: Journal.OperationWindow) => {
      windows.push(window);
      return Promise.resolve<Journal.GetOperationsResult>(
        window.offset === 3
          ? {
              kind: "read",
              page: { operations: older, hasNextPage: true },
            }
          : {
              kind: "read",
              page: {
                operations: [
                  {
                    id: Journal.parseOperationId("o1"),
                    plant: Journal.parsePlantId("p1"),
                    date: Journal.parseInstant("2026-01-01T00:00:00Z"),
                    details: {
                      kind: "care",
                      actions: new Set(["watered"]),
                      pesticides: new Set(),
                      moisture: "wet",
                      maybeNote: null,
                    },
                  },
                ],
                hasNextPage: false,
              },
            },
      );
    });
    Testing.render(() => (
      <OperationHistory
        plant={recent.plant}
        substrateComponents={[]}
        pesticides={[]}
        getOperations={getOperations}
        operationChange={operationChange()}
        onEdit={(operation) => {
          editedOperations.push(operation);
        }}
      />
    ));

    const show = Testing.screen.getByRole("button", { name: "Show operation history" });
    show.focus();
    await user.click(show);

    const table = await Testing.screen.findByRole("table");
    Vitest.expect(Testing.within(table).getAllByRole("columnheader")).toHaveLength(5);
    Vitest.expect(Testing.within(table).getAllByText("03.03.2026")).toHaveLength(2);
    const firstDate = Testing.within(table).getAllByText("03.03.2026")[0];
    Vitest.expect(firstDate).toHaveAttribute("datetime", "2026-03-03T00:00:00Z");
    Vitest.expect(Testing.within(table).getByText("Long note")).toBeInTheDocument();
    Vitest.expect(windows).toEqual([{ offset: 3, size: 10 }]);
    const hide = Testing.screen.getByRole("button", { name: "Hide operation history" });
    await Testing.waitFor(() => {
      Vitest.expect(hide).toHaveFocus();
    });

    await user.click(
      Testing.within(table).getByRole("button", {
        name: "Edit historical care operation 1 from 03.03.2026",
      }),
    );
    Vitest.expect(
      Testing.within(table).getByRole("button", {
        name: "Edit historical care operation 2 from 03.03.2026",
      }),
    ).toBeInTheDocument();
    Vitest.expect(editedOperations).toEqual([firstOlder]);

    // Card list edit: clicking the card-list twin also fires onEdit
    const cards = Testing.screen.getByRole("list", { name: "Older operations" });
    await user.click(
      Testing.within(cards).getByRole("button", {
        name: "Edit historical care operation 1 from 03.03.2026",
      }),
    );
    Vitest.expect(editedOperations).toEqual([firstOlder, firstOlder]);
    setOperationChange({
      kind: "edited",
      operation: {
        ...firstOlder,
        details: { ...firstOlder.details, maybeNote: Journal.parseNote("Updated note") },
      },
    });
    const editedTable = await Testing.screen.findByRole("table");
    Vitest.expect(await Testing.within(editedTable).findByText("Updated note")).toBeInTheDocument();

    await user.click(Testing.screen.getByRole("button", { name: "Next" }));
    const pageTwo = await Testing.screen.findByText("Page 2");
    await Testing.waitFor(() => {
      Vitest.expect(pageTwo).toHaveFocus();
    });
    Vitest.expect(windows).toEqual([
      { offset: 3, size: 10 },
      { offset: 13, size: 10 },
    ]);
    await user.click(Testing.screen.getByRole("button", { name: "Previous" }));
    const pageOne = await Testing.screen.findByText("Page 1");
    await Testing.waitFor(() => {
      Vitest.expect(pageOne).toHaveFocus();
    });
    Vitest.expect(windows.at(-1)).toEqual({ offset: 3, size: 10 });

    setOperationChange({ kind: "logged" });
    await Testing.waitFor(() => {
      Vitest.expect(getOperations).toHaveBeenCalledTimes(4);
    });
    setOperationChange(undefined);

    hide.focus();
    await user.click(hide);
    await Testing.waitFor(() => {
      Vitest.expect(
        Testing.screen.getByRole("button", { name: "Show operation history" }),
      ).toHaveFocus();
    });
    Vitest.expect(Testing.screen.getByLabelText("Operation history")).toHaveAttribute(
      "aria-hidden",
      "true",
    );
    setOperationChange({ kind: "logged" });
    Vitest.expect(getOperations).toHaveBeenCalledTimes(4);
  });

  Vitest.it("should preserve disclosure focus while retrying a failed page", async () => {
    const user = userEvent.setup();
    const getOperations = Vitest.vi
      .fn<(window: Journal.OperationWindow) => Promise<Journal.GetOperationsResult>>()
      .mockResolvedValueOnce({ kind: "readFailed", reason: new Error("private") })
      .mockResolvedValueOnce({
        kind: "read",
        page: { operations: [], hasNextPage: false },
      });
    Testing.render(() => (
      <OperationHistory
        plant={recent.plant}
        substrateComponents={[]}
        pesticides={[]}
        getOperations={getOperations}
        operationChange={undefined}
        onEdit={() => undefined}
      />
    ));

    await user.click(Testing.screen.getByRole("button", { name: "Show operation history" }));
    Vitest.expect(await Testing.screen.findByRole("alert")).toHaveTextContent(
      "Operation history could not be loaded.",
    );
    Vitest.expect(
      Testing.screen.getByRole("button", { name: "Hide operation history" }),
    ).toHaveFocus();
    Vitest.expect(Testing.screen.queryByText("private")).not.toBeInTheDocument();

    await user.click(Testing.screen.getByRole("button", { name: "Retry" }));
    Vitest.expect(await Testing.screen.findByText("No older operations.")).toBeInTheDocument();
    Vitest.expect(getOperations).toHaveBeenCalledTimes(2);
  });

  Vitest.it(
    "should preserve loading state when an edit arrives and the request rejects",
    async () => {
      const user = userEvent.setup();
      let rejectRequest!: (reason?: unknown) => void;
      const pending = new Promise<Journal.GetOperationsResult>((_, reject) => {
        rejectRequest = reject;
      });
      const [operationChange, setOperationChange] = createSignal<OperationHistoryChange>();
      Testing.render(() => (
        <OperationHistory
          plant={recent.plant}
          substrateComponents={[]}
          pesticides={[]}
          getOperations={() => pending}
          operationChange={operationChange()}
          onEdit={() => undefined}
        />
      ));

      await user.click(Testing.screen.getByRole("button", { name: "Show operation history" }));
      Vitest.expect(
        await Testing.screen.findByText("Loading operation history…"),
      ).toBeInTheDocument();
      setOperationChange({ kind: "edited", operation: recent });
      Vitest.expect(Testing.screen.getByText("Loading operation history…")).toBeInTheDocument();

      rejectRequest(new Error("private"));
      Vitest.expect(await Testing.screen.findByRole("alert")).toHaveTextContent(
        "Operation history could not be loaded.",
      );
    },
  );

  Vitest.it("should ignore a superseded history response", async () => {
    const user = userEvent.setup();
    let resolveSupersededResult!: (result: Journal.GetOperationsResult) => void;
    const supersededResult = new Promise<Journal.GetOperationsResult>((resolve) => {
      resolveSupersededResult = resolve;
    });
    const refreshedOperation: Journal.Operation = {
      id: Journal.parseOperationId("o3"),
      plant: Journal.parsePlantId("p1"),
      date: Journal.parseInstant("2026-03-03T00:00:00Z"),
      details: {
        kind: "care",
        actions: new Set(["watered"]),
        pesticides: new Set(),
        moisture: "wet",
        maybeNote: Journal.parseNote("Refreshed"),
      },
    };
    const getOperations = Vitest.vi
      .fn<(window: Journal.OperationWindow) => Promise<Journal.GetOperationsResult>>()
      .mockReturnValueOnce(supersededResult)
      .mockResolvedValueOnce({
        kind: "read",
        page: { operations: [refreshedOperation], hasNextPage: false },
      });
    const [operationChange, setOperationChange] = createSignal<OperationHistoryChange>();
    Testing.render(() => (
      <OperationHistory
        plant={recent.plant}
        substrateComponents={[]}
        pesticides={[]}
        getOperations={getOperations}
        operationChange={operationChange()}
        onEdit={() => undefined}
      />
    ));

    await user.click(Testing.screen.getByRole("button", { name: "Show operation history" }));
    setOperationChange({ kind: "logged" });
    const table = await Testing.screen.findByRole("table");
    Vitest.expect(await Testing.within(table).findByText("Refreshed")).toBeInTheDocument();

    resolveSupersededResult({
      kind: "read",
      page: { operations: older, hasNextPage: false },
    });
    await Promise.resolve();
    Vitest.expect(Testing.within(table).getByText("Refreshed")).toBeInTheDocument();
    Vitest.expect(Testing.within(table).queryByText("Long note")).not.toBeInTheDocument();
  });

  Vitest.it("should reset history when its index slot changes plant", async () => {
    const user = userEvent.setup();
    const [plant, setPlant] = createSignal(Journal.parsePlantId("p1"));
    const getOperations = Vitest.vi.fn(() =>
      Promise.resolve<Journal.GetOperationsResult>({
        kind: "read",
        page: { operations: older, hasNextPage: false },
      }),
    );
    Testing.render(() => (
      <OperationHistory
        plant={plant()}
        substrateComponents={[]}
        pesticides={[]}
        getOperations={getOperations}
        operationChange={undefined}
        onEdit={() => undefined}
      />
    ));

    await user.click(Testing.screen.getByRole("button", { name: "Show operation history" }));
    const firstTable = await Testing.screen.findByRole("table");
    Vitest.expect(await Testing.within(firstTable).findByText("Long note")).toBeInTheDocument();

    setPlant(Journal.parsePlantId("p2"));

    Vitest.expect(Testing.screen.queryByRole("table")).not.toBeInTheDocument();
    await user.click(Testing.screen.getByRole("button", { name: "Show operation history" }));
    await Testing.screen.findByRole("table");
    Vitest.expect(getOperations).toHaveBeenCalledTimes(2);
  });

  Vitest.it("should reload the current page after a deletion", async () => {
    const user = userEvent.setup();
    const [operationChange, setOperationChange] = createSignal<OperationHistoryChange>();
    const getOperations = Vitest.vi.fn(() =>
      Promise.resolve<Journal.GetOperationsResult>({
        kind: "read",
        page: { operations: older, hasNextPage: true },
      }),
    );
    Testing.render(() => (
      <OperationHistory
        plant={recent.plant}
        substrateComponents={[]}
        pesticides={[]}
        getOperations={getOperations}
        operationChange={operationChange()}
        onEdit={() => undefined}
      />
    ));

    await user.click(Testing.screen.getByRole("button", { name: "Show operation history" }));
    await Testing.screen.findByRole("table");

    setOperationChange({ kind: "deleted" });
    await Testing.waitFor(() => {
      Vitest.expect(getOperations).toHaveBeenCalledTimes(2);
    });
  });

  Vitest.it("should scroll to compensate for a shifted anchor when collapsing", async () => {
    const user = userEvent.setup();
    const getOperations = Vitest.vi.fn(() =>
      Promise.resolve<Journal.GetOperationsResult>({
        kind: "read",
        page: { operations: [], hasNextPage: false },
      }),
    );
    Testing.render(() => (
      <OperationHistory
        plant={recent.plant}
        substrateComponents={[]}
        pesticides={[]}
        getOperations={getOperations}
        operationChange={undefined}
        onEdit={() => undefined}
      />
    ));

    const toggle = Testing.screen.getByRole("button", { name: "Show operation history" });
    const tops = [100, 100, 140, 200, 200, 200];
    Vitest.vi
      .spyOn(toggle, "getBoundingClientRect")
      .mockImplementation(() => ({ top: tops.shift() }) as DOMRect);
    const scrollBySpy = Vitest.vi.spyOn(window, "scrollBy").mockImplementation(() => undefined);
    const disclosure = Testing.screen.getByLabelText("Operation history");

    await user.click(toggle);
    await Testing.screen.findByText("No older operations.");
    await user.click(Testing.screen.getByRole("button", { name: "Hide operation history" }));
    const unrelatedEvent = new Event("transitionend") as unknown as TransitionEvent;
    Object.defineProperty(unrelatedEvent, "propertyName", { value: "opacity" });
    disclosure.dispatchEvent(unrelatedEvent);
    Vitest.expect(scrollBySpy).not.toHaveBeenCalled();
    const shiftedEvent = new Event("transitionend") as unknown as TransitionEvent;
    Object.defineProperty(shiftedEvent, "propertyName", { value: "grid-template-rows" });
    disclosure.dispatchEvent(shiftedEvent);
    Vitest.expect(scrollBySpy).toHaveBeenCalledWith(0, 40);

    await user.click(Testing.screen.getByRole("button", { name: "Show operation history" }));
    await Testing.screen.findByText("No older operations.");
    await user.click(Testing.screen.getByRole("button", { name: "Hide operation history" }));
    const unshiftedEvent = new Event("transitionend") as unknown as TransitionEvent;
    Object.defineProperty(unshiftedEvent, "propertyName", { value: "grid-template-rows" });
    disclosure.dispatchEvent(unshiftedEvent);
    Vitest.expect(scrollBySpy).toHaveBeenCalledTimes(1);
  });

  Vitest.it(
    "should not double-fire the scroll compensation when collapsed twice before the transition ends",
    async () => {
      const user = userEvent.setup();
      const getOperations = Vitest.vi.fn(() =>
        Promise.resolve<Journal.GetOperationsResult>({
          kind: "read",
          page: { operations: [], hasNextPage: false },
        }),
      );
      Testing.render(() => (
        <OperationHistory
          plant={recent.plant}
          substrateComponents={[]}
          pesticides={[]}
          getOperations={getOperations}
          operationChange={undefined}
          onEdit={() => undefined}
        />
      ));

      const toggle = Testing.screen.getByRole("button", { name: "Show operation history" });
      const tops = [1, 2, 3, 4, 5];
      Vitest.vi
        .spyOn(toggle, "getBoundingClientRect")
        .mockImplementation(() => ({ top: tops.shift() }) as DOMRect);
      const scrollBySpy = Vitest.vi.spyOn(window, "scrollBy").mockImplementation(() => undefined);
      const disclosure = Testing.screen.getByLabelText("Operation history");

      await user.click(toggle);
      await Testing.screen.findByText("No older operations.");
      await user.click(Testing.screen.getByRole("button", { name: "Hide operation history" }));
      await user.click(Testing.screen.getByRole("button", { name: "Show operation history" }));
      await Testing.screen.findByText("No older operations.");
      await user.click(Testing.screen.getByRole("button", { name: "Hide operation history" }));

      const event = new Event("transitionend") as unknown as TransitionEvent;
      Object.defineProperty(event, "propertyName", { value: "grid-template-rows" });
      disclosure.dispatchEvent(event);
      Vitest.expect(scrollBySpy).toHaveBeenCalledTimes(1);
      Vitest.expect(scrollBySpy).toHaveBeenCalledWith(0, 1);
    },
  );

  Vitest.it("should focus a failed navigation and retry its requested page", async () => {
    const user = userEvent.setup();
    const secondPage: Journal.Operation = {
      id: Journal.parseOperationId("o1"),
      plant: Journal.parsePlantId("p1"),
      date: Journal.parseInstant("2026-01-01T00:00:00Z"),
      details: {
        kind: "care",
        actions: new Set(["watered"]),
        pesticides: new Set(),
        moisture: "wet",
        maybeNote: null,
      },
    };
    const getOperations = Vitest.vi
      .fn<(window: Journal.OperationWindow) => Promise<Journal.GetOperationsResult>>()
      .mockResolvedValueOnce({
        kind: "read",
        page: { operations: older, hasNextPage: true },
      })
      .mockResolvedValueOnce({ kind: "readFailed", reason: new Error("private") })
      .mockResolvedValueOnce({
        kind: "read",
        page: { operations: [secondPage], hasNextPage: false },
      });
    Testing.render(() => (
      <OperationHistory
        plant={recent.plant}
        substrateComponents={[]}
        pesticides={[]}
        getOperations={getOperations}
        operationChange={undefined}
        onEdit={() => undefined}
      />
    ));

    await user.click(Testing.screen.getByRole("button", { name: "Show operation history" }));
    await Testing.screen.findByRole("table");
    await user.click(Testing.screen.getByRole("button", { name: "Next" }));
    const failure = await Testing.screen.findByRole("alert");
    await Testing.waitFor(() => {
      Vitest.expect(failure).toHaveFocus();
    });
    await user.click(Testing.screen.getByRole("button", { name: "Retry" }));

    const pageTwo = await Testing.screen.findByText("Page 2");
    await Testing.waitFor(() => {
      Vitest.expect(pageTwo).toHaveFocus();
    });
    Vitest.expect(getOperations).toHaveBeenNthCalledWith(2, { offset: 13, size: 10 });
    Vitest.expect(getOperations).toHaveBeenNthCalledWith(3, { offset: 13, size: 10 });
  });

  Vitest.it(
    "should keep the focus-restore edit id on the viewport-visible operation view",
    async () => {
      const user = userEvent.setup();
      const listeners = new Set<(event: MediaQueryListEvent) => void>();
      let cards = true;
      Vitest.vi.stubGlobal("matchMedia", (media: string) => ({
        media,
        get matches() {
          return cards;
        },
        addEventListener: (_type: "change", listener: (event: MediaQueryListEvent) => void) => {
          listeners.add(listener);
        },
        removeEventListener: (_type: "change", listener: (event: MediaQueryListEvent) => void) => {
          listeners.delete(listener);
        },
      }));
      const getOperations = Vitest.vi.fn(() =>
        Promise.resolve<Journal.GetOperationsResult>({
          kind: "read",
          page: { operations: older, hasNextPage: true },
        }),
      );
      Testing.render(() => (
        <OperationHistory
          plant={recent.plant}
          substrateComponents={[]}
          pesticides={[]}
          getOperations={getOperations}
          operationChange={undefined}
          onEdit={() => undefined}
        />
      ));

      await user.click(Testing.screen.getByRole("button", { name: "Show operation history" }));
      const cardList = await Testing.screen.findByRole("list", { name: "Older operations" });
      const table = Testing.screen.getByRole("table");
      const editName = "Edit historical care operation 1 from 03.03.2026";
      const controlId = buildEditOperationControlId(firstOlder.id);

      // Narrow viewport: the card twin owns the focus-restore id; the table does not.
      Vitest.expect(document.querySelectorAll(`#${controlId}`)).toHaveLength(1);
      Vitest.expect(document.getElementById(controlId)).toBe(
        Testing.within(cardList).getByRole("button", { name: editName }),
      );
      Vitest.expect(
        Testing.within(table).getByRole("button", { name: editName }),
      ).not.toHaveAttribute("id");

      // Cross the breakpoint to the wide viewport: the id moves to the table twin.
      cards = false;
      listeners.forEach((listener) => {
        listener({ matches: cards } as MediaQueryListEvent);
      });

      Vitest.expect(document.querySelectorAll(`#${controlId}`)).toHaveLength(1);
      Vitest.expect(document.getElementById(controlId)).toBe(
        Testing.within(table).getByRole("button", { name: editName }),
      );
      Vitest.expect(
        Testing.within(cardList).getByRole("button", { name: editName }),
      ).not.toHaveAttribute("id");
    },
  );
});
