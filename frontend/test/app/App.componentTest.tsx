import { render, screen, waitFor, within } from "@solidjs/testing-library";
import userEvent, { type UserEvent } from "@testing-library/user-event";
import type { ComponentProps } from "solid-js";
import { afterEach, describe, expect, it, vi } from "vitest";
import { App } from "../../src/app/App";
import * as Journal from "../../src/domain/Journal";
import type { FeedEvent } from "../../src/domain/PlantAttention";

describe("App", () => {
  afterEach(() => {
    vi.useRealTimers();
    window.history.replaceState(null, "", "/");
  });

  it("should show the loaded garden after the loading state", async () => {
    const calls: Calls = { writes: [], plantReads: [], operationReads: [] };

    buildApp(calls, {});
    const loading = screen.getByText("Loading your journal…");

    expect(await screen.findByRole("article", { name: "Fern" })).toBeInTheDocument();
    expect(loading).not.toBeInTheDocument();
    expect(screen.getByRole("button", { name: /Garden.*1 plant/ })).toBeInTheDocument();
    expect(calls).toEqual({
      writes: [],
      plantReads: [undefined],
      operationReads: [[fern.id, recent]],
    });
  });

  it("should report a garden that cannot be loaded", async () => {
    const calls: Calls = { writes: [], plantReads: [], operationReads: [] };

    buildApp(calls, { active: { kind: "readFailed", reason: new Error("private") } });

    expect(await screen.findByRole("alert")).toHaveTextContent("The journal could not be loaded.");
    expect(screen.queryByRole("article")).toBeNull();
  });

  it("should show the feed's attention on its plant's card", async () => {
    const calls: Calls = { writes: [], plantReads: [], operationReads: [] };
    const listeners: ((event: FeedEvent) => void)[] = [];
    buildApp(calls, {
      attention: {
        subscribe: (listener) => {
          listeners.push(listener);
          return () => undefined;
        },
      },
    });
    const pending = await screen.findByRole("complementary", {
      name: "Attention pending for Fern",
    });

    for (const listen of listeners) listen({ kind: "projection", projection: fernUnavailable });

    expect(
      await screen.findByRole("img", { name: "Watering cadence unavailable" }),
    ).toBeInTheDocument();
    expect(pending).not.toBeInTheDocument();
  });

  it("should report the journal as unloadable when the feed names a plant outside the garden", async () => {
    const calls: Calls = { writes: [], plantReads: [], operationReads: [] };
    const listeners: ((event: FeedEvent) => void)[] = [];
    buildApp(calls, {
      active: { kind: "read", plants: [monstera] },
      attention: {
        subscribe: (listener) => {
          listeners.push(listener);
          return () => undefined;
        },
      },
    });
    await screen.findByRole("article", { name: "Monstera deliciosa" });

    for (const listen of listeners) listen({ kind: "projection", projection: fernUnavailable });

    expect(await screen.findByRole("alert")).toHaveTextContent("The journal could not be loaded.");
    expect(screen.queryByRole("article")).toBeNull();
  });

  it("should create a plant from the cemetery, then show the garden and focus its toggle", async () => {
    const user = userEvent.setup();
    const calls: Calls = { writes: [], plantReads: [], operationReads: [] };
    const monstera = plantOf("p2", "Monstera deliciosa", null, "active");
    const responses: Partial<Responses> = { createPlant: { kind: "created", plant: monstera } };
    buildApp(calls, responses);
    await user.click(await screen.findByRole("button", { name: /Cemetery/ }));
    await screen.findByRole("region", { name: "Cemetery" });
    responses.active = { kind: "read", plants: [fern, monstera] };

    await submitNewPlant(user);

    expect(await screen.findByRole("article", { name: "Monstera deliciosa" })).toBeInTheDocument();
    expect(screen.getByRole("region", { name: "Garden" })).toBeInTheDocument();
    expect(screen.queryByRole("dialog", { name: "Plant editor" })).toBeNull();
    expect(screen.getByRole("button", { name: /Garden.*2 plants/ })).toHaveFocus();
    expect(window.location.search).toBe("");
    expect(calls.writes).toEqual([
      [
        "createPlant",
        {
          species: Journal.parseSpecies("Monstera deliciosa"),
          maybeNickname: null,
          location: Journal.parseLocation("Kitchen"),
          substrate: fern.details.substrate,
        },
      ],
    ]);
  });

  it("should report a created plant whose garden cannot be reloaded", async () => {
    const user = userEvent.setup();
    const calls: Calls = { writes: [], plantReads: [], operationReads: [] };
    const monstera = plantOf("p2", "Monstera deliciosa", null, "active");
    const responses: Partial<Responses> = { createPlant: { kind: "created", plant: monstera } };
    buildApp(calls, responses);
    await screen.findByRole("article", { name: "Fern" });
    responses.active = { kind: "readFailed", reason: new Error("private") };

    await submitNewPlant(user);

    expect(await screen.findByRole("alert")).toHaveTextContent(
      "Plant was saved, but the garden could not be loaded.",
    );
    expect(screen.queryByRole("dialog", { name: "Plant editor" })).toBeNull();
  });

  it("should save an edited plant, close its editor and refocus its edit control", async () => {
    const user = userEvent.setup();
    const calls: Calls = { writes: [], plantReads: [], operationReads: [] };
    buildApp(calls, { editPlant: { kind: "edited" } });
    await screen.findByRole("article", { name: "Fern" });

    await submitPlantEdit(user);

    await waitFor(() => {
      expect(screen.getByRole("button", { name: "Edit Fern" })).toHaveFocus();
    });
    expect(screen.queryByRole("dialog", { name: "Plant editor" })).toBeNull();
    expect(calls.writes).toEqual([
      [
        "editPlant",
        fern.id,
        {
          species: fern.details.species,
          maybeNickname: fern.details.maybeNickname,
          location: fern.details.location,
          substrate: fern.details.substrate,
        },
      ],
    ]);
  });

  it.each([
    {
      submit: submitNewPlant,
      responses: { createPlant: { kind: "unknownComponent" } },
      message: "Choose known substrate components.",
    },
    {
      submit: submitNewPlant,
      responses: { createPlant: { kind: "catalogReadFailed", reason: new Error("private") } },
      message: "The substrate catalog could not be read. Try again.",
    },
    {
      submit: submitNewPlant,
      responses: { createPlant: { kind: "createFailed", reason: new Error("private") } },
      message: "The plant could not be saved.",
    },
    {
      submit: submitPlantEdit,
      responses: { editPlant: { kind: "plantMissing" } },
      message: "This plant no longer exists.",
    },
    {
      submit: submitPlantEdit,
      responses: { editPlant: { kind: "plantArchived" } },
      message: "This plant is archived and can no longer be edited.",
    },
    {
      submit: submitPlantEdit,
      responses: { editPlant: { kind: "editFailed", reason: new Error("private") } },
      message: "The plant could not be saved.",
    },
  ] satisfies {
    submit: (user: UserEvent) => Promise<void>;
    responses: Partial<Responses>;
    message: string;
  }[])(
    "should keep the plant editor open and explain $responses",
    async ({ submit, responses, message }) => {
      const user = userEvent.setup();
      const calls: Calls = { writes: [], plantReads: [], operationReads: [] };
      buildApp(calls, responses);
      await screen.findByRole("article", { name: "Fern" });

      await submit(user);

      const editor = screen.getByRole("dialog", { name: "Plant editor" });
      expect(await within(editor).findByRole("alert")).toHaveTextContent(message);
    },
  );

  const winter = {
    id: Journal.parseDormancyPeriodId("winter"),
    startedAt: Journal.parseCalendarDate("2026-03-01"),
    endedAt: null,
  };

  it.each([
    { response: { kind: "edited", periods: [winter] }, dormant: ["Fern"], alert: null },
    {
      response: { kind: "invalid" },
      dormant: [],
      alert: "Dormancy could not be changed.",
    },
  ] satisfies {
    response: Journal.EditDormancyResult;
    dormant: string[];
    alert: string | null;
  }[])(
    "should show only the edited plant as dormant after an $response.kind dormancy save",
    async ({ response, dormant, alert }) => {
      const user = userEvent.setup();
      const calls: Calls = { writes: [], plantReads: [], operationReads: [] };
      buildApp(calls, {
        active: { kind: "read", plants: [fern, monstera] },
        editDormancy: response,
      });
      await user.click(await screen.findByRole("button", { name: "Edit Fern" }));
      await user.click(screen.getByRole("button", { name: "Dormancy" }));
      await user.click(screen.getByRole("button", { name: "Start dormancy" }));

      await user.click(
        within(screen.getByRole("alertdialog")).getByRole("button", { name: "Start dormancy" }),
      );

      await waitFor(() => {
        expect(
          screen.queryByRole("alertdialog")?.querySelector('[role="alert"]')?.textContent ?? null,
        ).toBe(alert);
      });
      expect(
        screen
          .queryAllByRole("complementary", { name: "Dormant" })
          .map((aside) => aside.closest("article")?.getAttribute("aria-label")),
      ).toEqual(dormant);
      expect(calls.writes).toEqual([["editDormancy", fern.id, { kind: "start" }]]);
    },
  );

  it("should archive a plant still on the attention feed, close its editor and refresh the garden", async () => {
    const user = userEvent.setup();
    const calls: Calls = { writes: [], plantReads: [], operationReads: [] };
    const listeners: ((event: FeedEvent) => void)[] = [];
    const responses: Partial<Responses> = {
      archivePlant: { kind: "archived" },
      attention: {
        subscribe: (listener) => {
          listeners.push(listener);
          return () => undefined;
        },
      },
    };
    buildApp(calls, responses);
    await user.click(await screen.findByRole("button", { name: "Edit Fern" }));
    for (const listen of listeners) listen({ kind: "projection", projection: fernUnavailable });
    await user.click(screen.getByRole("button", { name: "Move to cemetery" }));
    responses.active = { kind: "read", plants: [] };
    responses.archivedCount = { kind: "read", count: Journal.parseNonNegativeInt(1) };

    await confirmArchive(user);

    expect(await screen.findByRole("button", { name: /Cemetery.*1 plant/ })).toBeInTheDocument();
    expect(screen.queryByRole("article", { name: "Fern" })).toBeNull();
    expect(screen.queryByRole("dialog", { name: "Plant editor" })).toBeNull();
    expect(screen.queryByRole("alert")).toBeNull();
    expect(calls.writes).toEqual([["archivePlant", fern.id]]);
  });

  it.each([
    { response: { kind: "plantMissing" }, message: "This plant no longer exists." },
    { response: { kind: "alreadyArchived" }, message: "This plant was already archived." },
    {
      response: { kind: "archiveFailed", reason: new Error("private") },
      message: "The plant could not be archived.",
    },
  ] satisfies { response: Journal.ArchivePlantResult; message: string }[])(
    "should keep the archive warning open and explain $response.kind",
    async ({ response, message }) => {
      const user = userEvent.setup();
      const calls: Calls = { writes: [], plantReads: [], operationReads: [] };
      buildApp(calls, { archivePlant: response });
      await user.click(await screen.findByRole("button", { name: "Edit Fern" }));
      await user.click(screen.getByRole("button", { name: "Move to cemetery" }));

      await confirmArchive(user);

      expect(await within(screen.getByRole("alertdialog")).findByRole("alert")).toHaveTextContent(
        message,
      );
    },
  );

  it("should log an operation, close its editor and refocus the log control", async () => {
    const user = userEvent.setup();
    const calls: Calls = { writes: [], plantReads: [], operationReads: [] };
    vi.useFakeTimers({ toFake: ["Date"] });
    vi.setSystemTime("2026-03-02T09:30:00Z");
    buildApp(calls, {
      pesticides: [neem],
      logOperation: { kind: "logged", id: careOperation.id },
    });
    await user.click(await screen.findByRole("button", { name: "Log operation for Fern" }));
    await user.click(screen.getByRole("checkbox", { name: "Pesticide" }));
    await user.click(screen.getByRole("checkbox", { name: "Neem oil" }));

    await user.click(screen.getByRole("button", { name: "Save operation" }));

    await waitFor(() => {
      expect(screen.getByRole("button", { name: "Log operation for Fern" })).toHaveFocus();
    });
    expect(screen.queryByRole("dialog", { name: "Operation editor" })).toBeNull();
    expect(calls.writes).toEqual([
      [
        "logOperation",
        fern.id,
        Journal.parseInstant("2026-03-02T09:30:00.000Z"),
        {
          kind: "care",
          actions: new Set(["pesticide"]),
          pesticides: new Set([neem.id]),
          moisture: "noReading",
          maybeNote: null,
        },
      ],
    ]);
  });

  it("should read a plant's older operations when its history is expanded", async () => {
    const user = userEvent.setup();
    const calls: Calls = { writes: [], plantReads: [], operationReads: [] };
    buildApp(calls, {
      operations: { kind: "read", page: { operations: [careOperation], hasNextPage: true } },
    });

    await user.click(await screen.findByRole("button", { name: "Show operation history" }));

    expect(
      new Set(
        (await screen.findAllByRole("button", { name: /^Edit historical/ })).map(
          (edit) => edit.ariaLabel,
        ),
      ),
    ).toEqual(new Set(["Edit historical care operation 1 from 03.03.2026"]));
    expect(calls.operationReads).toEqual([
      [fern.id, recent],
      [fern.id, { offset: Journal.parseNonNegativeInt(3), size: Journal.parsePositiveInt(10) }],
    ]);
  });

  it.each([
    { response: { kind: "logged", id: careOperation.id }, plantReads: [undefined, undefined] },
    { response: { kind: "loggingFailed", reason: new Error("private") }, plantReads: [undefined] },
  ] satisfies { response: Journal.LogOperationResult; plantReads: undefined[] }[])(
    "should leave a reopened operation editor untouched by a late $response.kind save",
    async ({ response, plantReads }) => {
      const user = userEvent.setup();
      const calls: Calls = { writes: [], plantReads: [], operationReads: [] };
      let finishSave: (result: Journal.LogOperationResult) => void = () => undefined;
      buildApp(calls, {
        logOperation: new Promise((resolve) => {
          finishSave = resolve;
        }),
      });
      await screen.findByRole("article", { name: "Fern" });
      await submitNewOperation(user);
      await user.keyboard("{Escape}");
      await user.click(screen.getByRole("button", { name: "Log operation for Fern" }));
      const editor = screen.getByRole("dialog", { name: "Operation editor" });

      finishSave(response);

      await waitFor(() => {
        expect(calls.plantReads).toEqual(plantReads);
      });
      await new Promise((resolve) => setTimeout(resolve, 0));
      expect(editor).toBeInTheDocument();
      expect(within(editor).queryByRole("alert")).toBeNull();
    },
  );

  it("should save an archived plant's operation and refresh the cemetery", async () => {
    const user = userEvent.setup();
    const calls: Calls = { writes: [], plantReads: [], operationReads: [] };
    buildApp(calls, {
      archived: { kind: "read", plants: [archivedFern] },
      operations: { kind: "read", page: { operations: [careOperation], hasNextPage: false } },
      editOperation: { kind: "edited", operation: careOperation },
    });
    await user.click(await screen.findByRole("button", { name: /Cemetery/ }));

    await submitOperationEdit(user);

    await waitFor(() => {
      expect(screen.getByRole("button", { name: editCareOperation })).toHaveFocus();
    });
    expect(screen.queryByRole("dialog", { name: "Operation editor" })).toBeNull();
    expect(calls).toEqual({
      writes: [["editOperation", careOperation.id, careOperation.details]],
      plantReads: [undefined, "archived", "archived"],
      operationReads: [
        [fern.id, recent],
        [fern.id, recent],
        [fern.id, recent],
      ],
    });
  });

  it.each([
    {
      submit: submitNewOperation,
      responses: { logOperation: { kind: "plantArchived" } },
      message: "This plant is archived; new operations cannot be added.",
    },
    {
      submit: submitNewOperation,
      responses: { logOperation: { kind: "loggingFailed", reason: new Error("private") } },
      message: "The operation could not be saved.",
    },
    {
      submit: submitOperationEdit,
      responses: { editOperation: { kind: "operationMissing" } },
      message: "This operation no longer exists.",
    },
    {
      submit: submitOperationEdit,
      responses: { editOperation: { kind: "operationTypeMismatch" } },
      message: "The operation type cannot be changed.",
    },
    {
      submit: submitOperationEdit,
      responses: { editOperation: { kind: "editFailed", reason: new Error("private") } },
      message: "The operation could not be saved.",
    },
  ] satisfies {
    submit: (user: UserEvent) => Promise<void>;
    responses: Partial<Responses>;
    message: string;
  }[])(
    "should keep the operation editor open and explain $responses",
    async ({ submit, responses, message }) => {
      const user = userEvent.setup();
      const calls: Calls = { writes: [], plantReads: [], operationReads: [] };
      buildApp(calls, {
        ...responses,
        operations: { kind: "read", page: { operations: [careOperation], hasNextPage: false } },
      });
      await screen.findByRole("article", { name: "Fern" });

      await submit(user);

      const editor = screen.getByRole("dialog", { name: "Operation editor" });
      expect(await within(editor).findByRole("alert")).toHaveTextContent(message);
    },
  );

  it("should delete an operation, close its editor and refocus the log control", async () => {
    const user = userEvent.setup();
    const calls: Calls = { writes: [], plantReads: [], operationReads: [] };
    buildApp(calls, {
      operations: { kind: "read", page: { operations: [careOperation], hasNextPage: false } },
      deleteOperation: { kind: "deleted" },
    });

    await deleteCareOperation(user);

    await waitFor(() => {
      expect(screen.getByRole("button", { name: "Log operation for Fern" })).toHaveFocus();
    });
    expect(screen.queryByRole("dialog", { name: "Operation editor" })).toBeNull();
    expect(screen.queryByRole("alertdialog")).toBeNull();
    expect(calls.writes).toEqual([["deleteOperation", careOperation.id]]);
  });

  it.each([
    { response: { kind: "operationMissing" }, message: "This operation no longer exists." },
    {
      response: { kind: "cannotDeleteLatestRepot" },
      message: "This is the plant's current repot and cannot be deleted.",
    },
    {
      response: { kind: "deleteFailed", reason: new Error("private") },
      message: "The operation could not be deleted.",
    },
  ] satisfies { response: Journal.DeleteOperationResult; message: string }[])(
    "should keep the delete warning open and explain $response.kind",
    async ({ response, message }) => {
      const user = userEvent.setup();
      const calls: Calls = { writes: [], plantReads: [], operationReads: [] };
      buildApp(calls, {
        operations: { kind: "read", page: { operations: [careOperation], hasNextPage: false } },
        deleteOperation: response,
      });

      await deleteCareOperation(user);

      expect(await within(screen.getByRole("alertdialog")).findByRole("alert")).toHaveTextContent(
        message,
      );
    },
  );

  it.each([
    {
      editor: "plant editor",
      open: (user: UserEvent) => user.click(screen.getByRole("button", { name: "Add plant" })),
      response: { kind: "deleted" },
      remaining: [],
    },
    {
      editor: "operation editor",
      open: async (user: UserEvent) => {
        await user.click(screen.getByRole("button", { name: "Log operation for Fern" }));
        await user.selectOptions(screen.getByRole("combobox", { name: "Operation type" }), "repot");
      },
      response: { kind: "deleteFailed", reason: new Error("private") },
      remaining: ["The mix could not be deleted."],
    },
  ] satisfies {
    editor: string;
    open: (user: UserEvent) => Promise<void>;
    response: Journal.CatalogDeleteResult;
    remaining: string[];
  }[])(
    "should confirm deleting a substrate mix from the $editor with a $response.kind outcome",
    async ({ open, response, remaining }) => {
      const user = userEvent.setup();
      const calls: Calls = { writes: [], plantReads: [], operationReads: [] };
      buildApp(calls, {
        mixes: { kind: "read", entries: [barkMix] },
        deleteSubstrateMix: response,
      });
      await screen.findByRole("article", { name: "Fern" });
      await open(user);
      await user.click(screen.getByRole("button", { name: "Load saved mix" }));
      await user.click(screen.getByRole("button", { name: "Delete Bark mix" }));

      await user.click(screen.getByRole("button", { name: "Delete permanently" }));

      await waitFor(() => {
        expect(screen.queryAllByRole("alertdialog").map((dialog) => dialog.textContent)).toEqual(
          remaining.map((message) => expect.stringContaining(message) as string),
        );
      });
      expect(calls.writes).toEqual([["deleteSubstrateMix", barkMix.id]]);
    },
  );

  it.each([
    { open: "Add plant", collapse: "Collapse plant editor", editor: "Plant editor" },
    {
      open: "Log operation for Fern",
      collapse: "Collapse operation editor",
      editor: "Operation editor",
    },
  ])("should close the $editor without writing", async ({ open, collapse, editor }) => {
    const user = userEvent.setup();
    const calls: Calls = { writes: [], plantReads: [], operationReads: [] };
    buildApp(calls, {});
    await user.click(await screen.findByRole("button", { name: open }));

    await user.click(screen.getByRole("button", { name: collapse }));

    await waitFor(() => {
      expect(screen.queryByRole("dialog", { name: editor })).toBeNull();
    });
    expect(calls.writes).toEqual([]);
  });

  it.each([
    {
      confirmation: "archive",
      request: async (user: UserEvent) => {
        await user.click(screen.getByRole("button", { name: "Edit Fern" }));
        await user.click(screen.getByRole("button", { name: "Move to cemetery" }));
      },
    },
    {
      confirmation: "operation delete",
      request: async (user: UserEvent) => {
        await user.click(screen.getByRole("button", { name: editCareOperation }));
        await user.click(screen.getByRole("button", { name: "Delete" }));
      },
    },
    {
      confirmation: "mix delete",
      request: async (user: UserEvent) => {
        await user.click(screen.getByRole("button", { name: "Add plant" }));
        await user.click(screen.getByRole("button", { name: "Load saved mix" }));
        await user.click(screen.getByRole("button", { name: "Delete Bark mix" }));
      },
    },
  ])("should dismiss the $confirmation confirmation without writing", async ({ request }) => {
    const user = userEvent.setup();
    const calls: Calls = { writes: [], plantReads: [], operationReads: [] };
    buildApp(calls, {
      operations: { kind: "read", page: { operations: [careOperation], hasNextPage: false } },
      mixes: { kind: "read", entries: [barkMix] },
    });
    await screen.findByRole("article", { name: "Fern" });
    await request(user);
    const confirmation = screen.getByRole("alertdialog");

    await user.click(within(confirmation).getByRole("button", { name: "Cancel" }));

    expect(confirmation).not.toBeInTheDocument();
    expect(calls.writes).toEqual([]);
  });

  it("should load the cemetery only when it is opened and keep the view in the URL", async () => {
    const user = userEvent.setup();
    const calls: Calls = { writes: [], plantReads: [], operationReads: [] };
    buildApp(calls, { archived: { kind: "read", plants: [archivedFern] } });
    const cemetery = await screen.findByRole("button", { name: /Cemetery/ });
    const unopened = [...calls.plantReads];

    await user.click(cemetery);
    await screen.findByRole("region", { name: "Cemetery" });
    const cemeteryUrl = window.location.search;
    await user.click(cemetery);
    await user.click(screen.getByRole("button", { name: /Garden/ }));
    const gardenUrl = window.location.search;
    await user.click(cemetery);
    await screen.findByRole("region", { name: "Cemetery" });

    expect(unopened).toEqual([undefined]);
    expect(cemeteryUrl).toBe("?view=cemetery");
    expect(gardenUrl).toBe("");
    expect(calls.plantReads).toEqual([undefined, "archived", "archived"]);
  });

  it("should open the cemetery from its URL and follow browser navigation", async () => {
    const calls: Calls = { writes: [], plantReads: [], operationReads: [] };
    window.history.replaceState(null, "", "/?view=cemetery");
    buildApp(calls, { archived: { kind: "read", plants: [archivedFern] } });
    await screen.findByRole("region", { name: "Cemetery" });

    window.history.replaceState(null, "", "/");
    window.dispatchEvent(new PopStateEvent("popstate"));

    expect(await screen.findByRole("region", { name: "Garden" })).toBeInTheDocument();
    expect(screen.queryByRole("region", { name: "Cemetery" })).toBeNull();
    expect(calls.plantReads).toEqual([undefined, "archived"]);
  });

  it("should filter the shown plants by search without changing the view counts", async () => {
    const user = userEvent.setup();
    const calls: Calls = { writes: [], plantReads: [], operationReads: [] };
    buildApp(calls, { active: { kind: "read", plants: [fern, monstera] } });
    await screen.findByRole("article", { name: "Fern" });

    await user.type(screen.getByRole("searchbox"), "fern");
    const matching = screen.getAllByRole("article").map((card) => card.getAttribute("aria-label"));
    await user.type(screen.getByRole("searchbox"), "x");

    expect(matching).toEqual(["Fern"]);
    expect(screen.queryByRole("article")).toBeNull();
    expect(screen.getByText("No plants match your search.")).toHaveAttribute("role", "status");
    expect(screen.getByRole("button", { name: /Garden.*2 plants/ })).toBeInTheDocument();
  });

  it("should clear the search when switching views", async () => {
    const user = userEvent.setup();
    const calls: Calls = { writes: [], plantReads: [], operationReads: [] };
    buildApp(calls, {});
    await user.type(await screen.findByRole("searchbox"), "fern");

    await user.click(screen.getByRole("button", { name: /Cemetery/ }));

    expect(screen.getByRole("searchbox")).toHaveValue("");
  });

  it.each(["/", "/?view=cemetery"])(
    "should open and close the photos of a plant shown at %s",
    async (url) => {
      const user = userEvent.setup();
      const calls: Calls = { writes: [], plantReads: [], operationReads: [] };
      window.history.replaceState(null, "", url);
      buildApp(calls, { archived: { kind: "read", plants: [archivedFern] } });
      await user.click(await screen.findByRole("button", { name: "Photos for Fern" }));
      const photos = screen.getByRole("dialog", { name: "Photos for Fern" });

      await user.click(screen.getByRole("button", { name: "Close photos for Fern" }));

      await waitFor(() => {
        expect(photos).not.toBeInTheDocument();
      });
    },
  );
});

const plantOf = (
  id: string,
  species: string,
  nickname: string | null,
  status: Journal.PlantStatus,
): Journal.Plant => ({
  id: Journal.parsePlantId(id),
  registeredAt: Journal.parseInstant("2026-02-01T00:00:00Z"),
  details: {
    species: Journal.parseSpecies(species),
    maybeNickname: nickname === null ? null : Journal.parseNickname(nickname),
    location: Journal.parseLocation("Kitchen"),
    substrate: Journal.makeSubstrate([
      { component: perlite.id, share: Journal.parsePercentage(100) },
    ]),
    status,
  },
});

const perlite: Journal.SubstrateComponent = {
  id: Journal.parseSubstrateComponentId("00000000-0000-4000-8000-000000000003"),
  data: { name: Journal.parseSubstrateComponentName("Perlite"), maybeInfo: null },
  status: "active",
};
const fern = plantOf("p1", "Ficus lyrata", "Fern", "active");
const archivedFern = plantOf("p1", "Ficus lyrata", "Fern", "archived");
const monstera = plantOf("p2", "Monstera deliciosa", null, "active");
const recent = { offset: Journal.parseNonNegativeInt(0), size: Journal.parsePositiveInt(3) };
const careOperation: Journal.Operation = {
  id: Journal.parseOperationId("o1"),
  plant: fern.id,
  date: Journal.parseInstant("2026-03-03T00:00:00Z"),
  details: {
    kind: "care",
    actions: new Set(["watered"]),
    pesticides: new Set(),
    moisture: "wet",
    maybeNote: null,
  },
};
const editCareOperation = "Edit recent care operation 1 from 3rd of March";
const fernUnavailable: Journal.AttentionProjection = {
  measuredAt: Journal.parseInstant("2026-03-03T00:00:00Z"),
  plants: [
    {
      plant: fern.id,
      watering: {
        kind: "unavailable",
        sampleCount: Journal.parseNonNegativeInt(0),
        maybeElapsed: null,
      },
    },
  ],
};
const neem: Journal.Pesticide = {
  id: Journal.parsePesticideId("00000000-0000-4000-8001-000000000003"),
  data: { name: Journal.parsePesticideName("Neem oil"), type: "insecticide", maybeInfo: null },
  status: "active",
};
const barkMix: Journal.SubstrateMix = {
  id: Journal.parseSubstrateMixId("00000000-0000-4000-8000-000000000011"),
  name: Journal.parseSubstrateMixName("Bark mix"),
  maybeNotes: null,
  substrate: fern.details.substrate,
};

const submitNewPlant = async (user: UserEvent) => {
  await user.click(screen.getByRole("button", { name: "Add plant" }));
  const editor = within(screen.getByRole("dialog", { name: "Plant editor" }));
  await user.type(editor.getByRole("textbox", { name: "Species" }), "Monstera deliciosa");
  await user.type(editor.getByRole("textbox", { name: "Location" }), "Kitchen");
  await user.click(editor.getByRole("button", { name: "Save plant" }));
};

const submitPlantEdit = async (user: UserEvent) => {
  await user.click(screen.getByRole("button", { name: "Edit Fern" }));
  await user.click(screen.getByRole("button", { name: "Save" }));
};

const confirmArchive = (user: UserEvent) =>
  user.click(
    within(screen.getByRole("alertdialog")).getByRole("button", { name: "Move to cemetery" }),
  );

const submitNewOperation = async (user: UserEvent) => {
  await user.click(screen.getByRole("button", { name: "Log operation for Fern" }));
  await user.click(screen.getByRole("button", { name: "Save operation" }));
};

const submitOperationEdit = async (user: UserEvent) => {
  await user.click(await screen.findByRole("button", { name: editCareOperation }));
  await user.click(screen.getByRole("button", { name: "Save operation" }));
};

const deleteCareOperation = async (user: UserEvent) => {
  await user.click(await screen.findByRole("button", { name: editCareOperation }));
  await user.click(screen.getByRole("button", { name: "Delete" }));
  await user.click(
    within(screen.getByRole("alertdialog")).getByRole("button", { name: "Delete permanently" }),
  );
};

interface Calls {
  readonly writes: unknown[][];
  readonly plantReads: (Journal.PlantStatus | undefined)[];
  readonly operationReads: [Journal.PlantId, Journal.OperationWindow][];
}

interface Responses {
  active: Journal.GetPlantsResult;
  archived: Journal.GetPlantsResult;
  archivedCount: Journal.GetArchivedCountResult;
  operations: Journal.GetOperationsResult;
  mixes: Journal.CatalogReadResult<Journal.SubstrateMix>;
  createPlant: Journal.CreatePlantResult;
  editPlant: Journal.EditPlantResult;
  archivePlant: Journal.ArchivePlantResult;
  editDormancy: Journal.EditDormancyResult;
  logOperation: Journal.LogOperationResult | Promise<Journal.LogOperationResult>;
  editOperation: Journal.EditOperationResult;
  deleteOperation: Journal.DeleteOperationResult;
  deleteSubstrateMix: Journal.CatalogDeleteResult;
  pesticides: readonly Journal.Pesticide[];
  attention: ComponentProps<typeof App>["attention"];
}

const buildApp = (calls: Calls, responses: Partial<Responses>) => {
  const pending = new Promise<never>(() => undefined);
  const write = <R,>(response: R | Promise<R> | undefined, ...call: unknown[]): Promise<R> => {
    calls.writes.push(call);
    return Promise.resolve(response ?? pending);
  };
  const plants = {
    getPlants: (status?: Journal.PlantStatus) => {
      calls.plantReads.push(status);
      return Promise.resolve(
        {
          active: responses.active ?? { kind: "read", plants: [fern] },
          archived: responses.archived ?? { kind: "read", plants: [] },
        }[status ?? "active"],
      );
    },
    getArchivedCount: () =>
      Promise.resolve(
        responses.archivedCount ?? { kind: "read", count: Journal.parseNonNegativeInt(0) },
      ),
    getDormancy: () => Promise.resolve({ kind: "read", periods: [] }),
    createPlant: (details) => write(responses.createPlant, "createPlant", details),
    editPlant: (id, details) => write(responses.editPlant, "editPlant", id, details),
    archivePlant: (id) => write(responses.archivePlant, "archivePlant", id),
    editDormancy: (id, edit) => write(responses.editDormancy, "editDormancy", id, edit),
  } satisfies ComponentProps<typeof App>["plants"];
  const operations = {
    getOperationDates: () => Promise.resolve({ kind: "read", dates: { kind: "empty" } }),
    getOperations: (plant, window) => {
      calls.operationReads.push([plant, window]);
      return Promise.resolve(
        responses.operations ?? { kind: "read", page: { operations: [], hasNextPage: false } },
      );
    },
    logOperation: (id, date, details) =>
      write(responses.logOperation, "logOperation", id, date, details),
    editOperation: (id, details) => write(responses.editOperation, "editOperation", id, details),
    deleteOperation: (id) => write(responses.deleteOperation, "deleteOperation", id),
  } satisfies ComponentProps<typeof App>["operations"];
  const substrates = {
    getSubstrateComponents: () => Promise.resolve({ kind: "read", entries: [perlite] }),
    getSubstrateMixes: () => Promise.resolve(responses.mixes ?? { kind: "read", entries: [] }),
    addSubstrateComponent: () => pending,
    editSubstrateComponent: () => pending,
    archiveSubstrateComponent: () => pending,
    addSubstrateMix: () => pending,
    deleteSubstrateMix: (id) => write(responses.deleteSubstrateMix, "deleteSubstrateMix", id),
  } satisfies ComponentProps<typeof App>["substrates"];
  render(() => (
    <App
      plants={plants}
      operations={operations}
      attention={responses.attention ?? { subscribe: () => () => undefined }}
      substrates={substrates}
      pesticideCatalog={{
        list: () => Promise.resolve({ kind: "read", entries: responses.pesticides ?? [] }),
        add: () => pending,
        edit: () => pending,
        archive: () => pending,
      }}
      photos={{
        contentUrl: (photo) => `/photos/${photo}`,
        getPhotos: () => pending,
        addPhoto: () => pending,
        removePhoto: () => pending,
      }}
    />
  ));
};
