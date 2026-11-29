import { render, screen } from "@solidjs/testing-library";
import { expect, it } from "vitest";
import { MoistureGauge } from "../../src/app/MoistureGauge";

it.each([
  ["wet", "Wet"],
  ["moderatePlus", "Moderate +"],
  ["noReading", "N/A"],
  ["dry", "Dry"],
] as const)("should present %s as %s", (level, name) => {
  render(() => <MoistureGauge level={level} />);

  expect(screen.getByRole("img", { name })).toBeVisible();
});
