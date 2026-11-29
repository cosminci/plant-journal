import { render, screen } from "@solidjs/testing-library";
import userEvent from "@testing-library/user-event";
import { expect, it, vi } from "vitest";
import { InfoControl } from "../../src/app/InfoControl";

it("should expose information through focus, pointer activation, and Escape", async () => {
  const user = userEvent.setup();
  const escaped = vi.fn();
  render(() => (
    <div onKeyDown={escaped}>
      <InfoControl id="care-info" label="Information about care" notes="Apply weekly." />
    </div>
  ));

  const trigger = screen.getByRole("button", { name: "Information about care" });
  expect(trigger).toHaveAttribute("aria-describedby", "care-info");
  expect(screen.getByRole("tooltip")).toHaveTextContent("Apply weekly.");

  await user.click(trigger);
  expect(trigger.parentElement).toHaveAttribute("data-open");

  trigger.focus();
  await user.keyboard("{Enter}");
  expect(trigger.parentElement).toHaveAttribute("data-open");
  expect(trigger).toHaveFocus();

  await user.keyboard("{Escape}");
  expect(trigger.parentElement).not.toHaveAttribute("data-open");
  expect(trigger).not.toHaveFocus();
  // Enter bubbled to the surrounding handler; Escape did not (it stops propagation).
  expect(escaped).toHaveBeenCalledTimes(1);
});

it("should explain when no information was recorded", () => {
  render(() => <InfoControl id="empty-info" label="Information" notes={null} />);

  expect(screen.getByRole("tooltip")).toHaveTextContent("No notes.");
});

it("should render a caller-supplied trigger instead of the default label", () => {
  render(() => (
    <InfoControl
      id="custom-trigger-info"
      label="Pesticides applied"
      notes="Neem oil."
      trigger={<span data-testid="custom-trigger">glyph</span>}
    />
  ));

  const trigger = screen.getByRole("button", { name: "Pesticides applied" });
  expect(trigger).toContainElement(screen.getByTestId("custom-trigger"));
});
