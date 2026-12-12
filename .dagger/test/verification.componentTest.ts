import { describe, expect, it, vi } from "vitest";
import type { Selection } from "../src/domain";
import { verifySelection } from "../src/verification";

describe("verifySelection", () => {
  it.each<{ selection: Selection; expected: string[] }>([
    { selection: { kind: "none" }, expected: [] },
    { selection: { kind: "some", components: ["backend"] }, expected: ["backend", "contract"] },
    { selection: { kind: "some", components: ["frontend"] }, expected: ["frontend"] },
    { selection: { kind: "some", components: ["pipeline"] }, expected: ["pipeline"] },
    { selection: { kind: "all" }, expected: ["backend", "contract", "frontend", "pipeline"] },
  ])(
    "should run only $expected for a $selection.kind selection",
    async ({ selection, expected }) => {
      const { calls, gates } = buildRecordingGates();

      const result = await verifySelection(selection, gates);

      expect(calls).toEqual(expected);
      expect(result).toBe(
        expected.length ? `verify: ${expected.join(", ")} ok` : "verify: nothing affected",
      );
    },
  );

  it("should stop at the first failing gate", async () => {
    const { calls, gates } = buildRecordingGates();
    gates.contract.mockRejectedValueOnce(new Error("drift"));

    await expect(verifySelection({ kind: "all" }, gates)).rejects.toThrow("drift");

    expect(calls).toEqual(["backend"]);
    expect(gates.contract).toHaveBeenCalledOnce();
  });
});

function buildRecordingGates() {
  const calls: string[] = [];
  function buildGateSpy(name: string) {
    return vi.fn(() => {
      calls.push(name);
      return Promise.resolve("");
    });
  }
  return {
    calls,
    gates: {
      backend: buildGateSpy("backend"),
      contract: buildGateSpy("contract"),
      frontend: buildGateSpy("frontend"),
      pipeline: buildGateSpy("pipeline"),
    },
  };
}
