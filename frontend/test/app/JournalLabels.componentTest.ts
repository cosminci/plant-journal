import { expect, it } from "vitest";
import { formatRecentDate } from "../../src/app/JournalLabels";

it.each([
  [1, "1st"],
  [2, "2nd"],
  [3, "3rd"],
  [11, "11th"],
  [12, "12th"],
  [13, "13th"],
  [21, "21st"],
  [31, "31st"],
])("should format day %d with the correct suffix", (day, ordinal) => {
  const date = new Date(2026, 0, day).toISOString();

  expect(formatRecentDate(date)).toBe(`${ordinal} of January`);
});
