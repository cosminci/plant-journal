import { render, screen } from "@solidjs/testing-library";
import userEvent from "@testing-library/user-event";
import { afterEach, describe, expect, it, vi } from "vitest";
import { JournalHeader } from "../../src/app/JournalHeader";
import type { FeedConnectionState } from "../../src/domain/PlantAttention";

const baseProps = {
  loaded: true,
  gardenCount: 2,
  cemeteryCount: 1,
  selected: "garden" as const,
  connectionState: "connected" as FeedConnectionState,
  lastUpdateAt: undefined as number | undefined,
  searchQuery: "",
  onSelect: () => undefined,
  onAddPlant: () => undefined,
  onSearchQuery: () => undefined,
};

describe("journal header backend indicator", () => {
  afterEach(() => {
    vi.useRealTimers();
  });

  it("should label the backend indicator with its connection state", () => {
    const states: FeedConnectionState[] = ["connecting", "connected", "disconnected"];

    for (const state of states) {
      const { unmount } = render(() => <JournalHeader {...baseProps} connectionState={state} />);

      const indicator = screen.getByRole("status", { name: `Backend ${state}` });
      expect(indicator).toHaveTextContent("Backend");
      unmount();
    }
  });

  it("should place the backend indicator before the add-plant control", () => {
    render(() => <JournalHeader {...baseProps} />);

    const indicator = screen.getByRole("status", { name: "Backend connected" });
    const addPlant = screen.getByRole("button", { name: "Add plant" });

    const indicatorPrecedesAddPlant =
      indicator.compareDocumentPosition(addPlant) & Node.DOCUMENT_POSITION_FOLLOWING;
    expect(indicatorPrecedesAddPlant).toBeTruthy();
  });

  it("should keep the backend indicator visible before the journal loads, hiding add-plant and search", () => {
    render(() => <JournalHeader {...baseProps} loaded={false} />);

    expect(screen.getByRole("status", { name: "Backend connected" })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Add plant" })).toBeNull();
    expect(screen.queryByRole("searchbox")).toBeNull();
  });

  it("should await the first attention update before reporting freshness", () => {
    render(() => <JournalHeader {...baseProps} lastUpdateAt={undefined} />);

    const pill = screen.getByRole("status", { name: "Backend connected" });
    expect(pill).toContainElement(screen.getByText("Awaiting first update"));
  });

  it("should report a recent update as just updated for the first five seconds", () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date("2026-01-01T00:00:05Z"));
    const lastUpdateAt = Date.parse("2026-01-01T00:00:00Z");

    render(() => <JournalHeader {...baseProps} lastUpdateAt={lastUpdateAt} />);

    expect(screen.getByText("Just updated")).toBeInTheDocument();
  });

  it("should report and tick the elapsed time once an update ages past five seconds", () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date("2026-01-01T00:00:06Z"));
    const lastUpdateAt = Date.parse("2026-01-01T00:00:00Z");

    render(() => <JournalHeader {...baseProps} lastUpdateAt={lastUpdateAt} />);
    expect(screen.getByText("Updated 6s ago")).toBeInTheDocument();

    vi.advanceTimersByTime(2000);

    expect(screen.getByText("Updated 8s ago")).toBeInTheDocument();
  });
});

describe("journal header search box", () => {
  it("should place the search box between add-plant and the garden/cemetery toggle", () => {
    render(() => <JournalHeader {...baseProps} />);

    const addPlant = screen.getByRole("button", { name: "Add plant" });
    const search = screen.getByRole("searchbox", {
      name: "Search plants by nickname, species, or location",
    });
    const gardenToggle = screen.getByRole("button", { name: /Garden,/ });

    expect(
      addPlant.compareDocumentPosition(search) & Node.DOCUMENT_POSITION_FOLLOWING,
    ).toBeTruthy();
    expect(
      search.compareDocumentPosition(gardenToggle) & Node.DOCUMENT_POSITION_FOLLOWING,
    ).toBeTruthy();
  });

  it("should report typed input through onSearchQuery", async () => {
    const user = userEvent.setup();
    const onSearchQuery = vi.fn();
    render(() => <JournalHeader {...baseProps} onSearchQuery={onSearchQuery} />);

    await user.clear(screen.getByRole("searchbox"));
    await user.type(screen.getByRole("searchbox"), "fern");

    expect(onSearchQuery).toHaveBeenCalledWith("fern");
  });
});
