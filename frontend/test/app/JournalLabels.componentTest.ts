import * as Journal from "../../src/domain/Journal";
import { expect, it } from "vitest";
import {
  describeSubstrateComponentArchiveFailure,
  formatRecentDate,
  formatSubstrate,
  resolvePesticideLabel,
} from "../../src/app/JournalLabels";

it.each([
  [1, "1st"],
  [2, "2nd"],
  [3, "3rd"],
  [11, "11th"],
  [12, "12th"],
  [13, "13th"],
  [21, "21st"],
  [24, "24th"],
  [31, "31st"],
])("should format day %d with the correct suffix", (day, ordinal) => {
  const date = new Date(2026, 0, day).toISOString();

  expect(formatRecentDate(date)).toBe(`${ordinal} of January`);
});

it("should name catalog entries missing from the catalog as unknown", () => {
  const perlite: Journal.SubstrateComponent = {
    id: Journal.parseSubstrateComponentId("00000000-0000-4000-8000-000000000003"),
    data: { name: Journal.parseSubstrateComponentName("Perlite"), maybeInfo: null },
    status: "active",
  };
  const substrate = Journal.makeSubstrate([
    { component: perlite.id, share: Journal.parsePercentage(60) },
    {
      component: Journal.parseSubstrateComponentId("00000000-0000-4000-8000-000000000099"),
      share: Journal.parsePercentage(40),
    },
  ]);
  const pesticide = Journal.parsePesticideId("10000000-0000-4000-8001-000000000099");

  const substrateLabel = formatSubstrate(substrate, [perlite]);
  const pesticideLabel = resolvePesticideLabel(pesticide, []);

  expect(substrateLabel).toBe("Perlite 60%, Unknown component 40%");
  expect(pesticideLabel).toBe("Unknown pesticide");
});

it.each([
  { result: { kind: "componentMissing" }, message: "This substrate component no longer exists." },
  {
    result: { kind: "alreadyArchived" },
    message: "This substrate component was already archived.",
  },
  {
    result: { kind: "archiveFailed", reason: new Error("offline") },
    message: "The substrate component could not be archived.",
  },
] as const)("should explain a $result.kind substrate component archive", (row) => {
  const message = describeSubstrateComponentArchiveFailure(row.result);

  expect(message).toBe(row.message);
});
