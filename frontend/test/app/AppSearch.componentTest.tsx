import { render, screen, waitFor } from "@solidjs/testing-library";
import userEvent from "@testing-library/user-event";
import { describe, expect, it } from "vitest";
import { App } from "../../src/app/App";
import { parseInstant } from "../../src/domain/Journal";
import * as Journal from "../../src/domain/Journal";
import * as JournalFixtures from "./JournalTestSupport";

const bothPlantsAttention: Journal.AttentionProjection = {
  measuredAt: parseInstant("2026-01-01T00:00:00Z"),
  plants: [
    {
      plant: JournalFixtures.buildFicus().id,
      watering: {
        kind: "unavailable",
        sampleCount: Journal.parseNonNegativeInt(0),
        maybeElapsed: null,
      },
    },
    {
      plant: JournalFixtures.buildMonstera().id,
      watering: {
        kind: "unavailable",
        sampleCount: Journal.parseNonNegativeInt(0),
        maybeElapsed: null,
      },
    },
  ],
};

const renderJournal = (journal: ReturnType<typeof JournalFixtures.buildJournal>) =>
  render(() => (
    <App
      plants={journal}
      operations={journal}
      attention={journal}
      substrates={journal}
      pesticideCatalog={journal}
      photos={JournalFixtures.noopPhotoClient}
    />
  ));

describe("searching the journal", () => {
  it("should filter the active view live by nickname, species, or location, case-insensitively", async () => {
    const user = userEvent.setup();
    const journal = JournalFixtures.buildJournal({
      attentionProjection: bothPlantsAttention,
      getOperationsByPlantId: {
        p1: [JournalFixtures.buildOperationsReadResult()],
        p2: [JournalFixtures.buildOperationsReadResult()],
      },
    });

    renderJournal(journal);

    await screen.findByRole("article", { name: "Fern" });
    const search = screen.getByRole("searchbox");

    await user.clear(search);
    await user.type(search, "fern");
    expect(screen.getByRole("article", { name: "Fern" })).toBeInTheDocument();
    expect(screen.queryByRole("article", { name: "Monstera deliciosa" })).toBeNull();

    await user.clear(search);
    await user.type(search, "KITCHEN");
    expect(screen.queryByRole("article", { name: "Fern" })).toBeNull();
    expect(screen.getByRole("article", { name: "Monstera deliciosa" })).toBeInTheDocument();

    await user.clear(search);
    expect(screen.getByRole("article", { name: "Fern" })).toBeInTheDocument();
    expect(screen.getByRole("article", { name: "Monstera deliciosa" })).toBeInTheDocument();
  });

  it("should show an accessible empty-state message when no plant matches", async () => {
    const user = userEvent.setup();
    const journal = JournalFixtures.buildJournal({
      attentionProjection: bothPlantsAttention,
      getOperationsByPlantId: {
        p1: [JournalFixtures.buildOperationsReadResult()],
        p2: [JournalFixtures.buildOperationsReadResult()],
      },
    });

    renderJournal(journal);

    await screen.findByRole("article", { name: "Fern" });
    await user.clear(screen.getByRole("searchbox"));
    await user.type(screen.getByRole("searchbox"), "cactus");

    const message = screen.getByText("No plants match your search.");
    expect(message).toHaveAttribute("role", "status");
    expect(screen.queryByRole("article")).toBeNull();
  });

  it("should leave the garden/cemetery toggle counts unaffected by the filter", async () => {
    const user = userEvent.setup();
    const journal = JournalFixtures.buildJournal({
      attentionProjection: bothPlantsAttention,
      getOperationsByPlantId: {
        p1: [JournalFixtures.buildOperationsReadResult()],
        p2: [JournalFixtures.buildOperationsReadResult()],
      },
    });

    renderJournal(journal);

    await screen.findByRole("article", { name: "Fern" });
    await user.clear(screen.getByRole("searchbox"));
    await user.type(screen.getByRole("searchbox"), "fern");

    expect(screen.getByRole("button", { name: /Garden.*2 plants/ })).toBeInTheDocument();
  });

  it("should filter the cemetery view live by species, nickname, or location", async () => {
    const user = userEvent.setup();
    const archivedFicus = {
      ...JournalFixtures.buildFicus(),
      details: { ...JournalFixtures.buildFicus().details, status: "archived" as const },
    };
    const archivedMonstera = {
      ...JournalFixtures.buildMonstera(),
      details: { ...JournalFixtures.buildMonstera().details, status: "archived" as const },
    };
    const base = JournalFixtures.buildJournal({
      attentionProjection: { measuredAt: parseInstant("2026-01-01T00:00:00Z"), plants: [] },
      getOperationsByPlantId: {
        p1: [JournalFixtures.buildOperationsReadResult()],
        p2: [JournalFixtures.buildOperationsReadResult()],
      },
    });
    const journal = {
      ...base,
      getPlants: (status?: string) =>
        Promise.resolve({
          kind: "read" as const,
          plants: status === "archived" ? [archivedFicus, archivedMonstera] : [],
        }),
      getArchivedCount: () =>
        Promise.resolve({ kind: "read" as const, count: Journal.parseNonNegativeInt(2) }),
    };

    renderJournal(journal);

    await user.click(await screen.findByRole("button", { name: /Cemetery.*2 plants/ }));
    await screen.findByRole("article", { name: "Fern" });
    await screen.findByRole("article", { name: "Monstera deliciosa" });

    const search = screen.getByRole("searchbox");
    await user.clear(search);
    await user.type(search, "kitchen");

    expect(screen.getByRole("article", { name: "Monstera deliciosa" })).toBeInTheDocument();
    expect(screen.queryByRole("article", { name: "Fern" })).toBeNull();

    await user.clear(search);
    expect(screen.getByRole("article", { name: "Fern" })).toBeInTheDocument();
    expect(screen.getByRole("article", { name: "Monstera deliciosa" })).toBeInTheDocument();
  });

  it("should clear the search query when switching between garden and cemetery", async () => {
    const user = userEvent.setup();
    const archivedPlant = {
      ...JournalFixtures.buildMonstera(),
      details: { ...JournalFixtures.buildMonstera().details, status: "archived" as const },
    };
    const base = JournalFixtures.buildJournal({
      attentionProjection: { measuredAt: parseInstant("2026-01-01T00:00:00Z"), plants: [] },
      getOperationsByPlantId: {
        p1: [JournalFixtures.buildOperationsReadResult()],
        p2: [JournalFixtures.buildOperationsReadResult()],
      },
    });
    const journal = {
      ...base,
      getPlants: (status?: string) =>
        Promise.resolve({
          kind: "read" as const,
          plants: status === "archived" ? [archivedPlant] : [JournalFixtures.buildFicus()],
        }),
      getArchivedCount: () =>
        Promise.resolve({ kind: "read" as const, count: Journal.parseNonNegativeInt(1) }),
    };

    renderJournal(journal);

    await screen.findByRole("article", { name: "Fern" });
    await user.clear(screen.getByRole("searchbox"));
    await user.type(screen.getByRole("searchbox"), "fern");
    expect(screen.getByRole("searchbox")).toHaveValue("fern");

    await user.click(await screen.findByRole("button", { name: /Cemetery/ }));
    await screen.findByRole("region", { name: "Cemetery" });

    expect(screen.getByRole("searchbox")).toHaveValue("");
    expect(screen.getByRole("article", { name: "Monstera deliciosa" })).toBeInTheDocument();

    await user.clear(screen.getByRole("searchbox"));
    await user.type(screen.getByRole("searchbox"), "monstera");
    await user.click(screen.getByRole("button", { name: /Garden/ }));

    await waitFor(() => {
      expect(screen.getByRole("searchbox")).toHaveValue("");
    });
    expect(screen.getByRole("article", { name: "Fern" })).toBeInTheDocument();
  });
});
