import { describe, expect, it, vi } from "vitest";
import { selectAffected } from "../src/selection";
import { verifySelection } from "../src/verification";

function recordGates() {
  const calls: string[] = [];
  function record(name: string) {
    return vi.fn(() => {
      calls.push(name);
      return Promise.resolve("");
    });
  }
  return {
    calls,
    gates: {
      backend: record("backend"),
      contract: record("contract"),
      frontend: record("frontend"),
      pipeline: record("pipeline"),
    },
  };
}

describe("verifySelection", () => {
  it.each([
    [[], []],
    [["backend/a.scala"], ["backend", "contract"]],
    [["frontend/a.ts"], ["frontend"]],
    [["scripts/local.py"], ["pipeline"]],
    [
      ["contract/openapi.yaml", "dagger.toml"],
      ["backend", "contract", "frontend", "pipeline"],
    ],
  ])("should run only the required gates for %j", async (paths, expected) => {
    const { calls, gates } = recordGates();
    const result = await verifySelection(selectAffected(paths), gates);
    expect(calls).toEqual(expected);
    expect(result).toBe(
      expected.length ? `verify: ${expected.join(", ")} ok` : "verify: nothing affected",
    );
  });

  it("should stop at the first failing gate", async () => {
    const { calls, gates } = recordGates();
    gates.contract.mockRejectedValueOnce(new Error("drift"));
    await expect(verifySelection({ kind: "all" }, gates)).rejects.toThrow("drift");
    expect(calls).toEqual(["backend"]);
    expect(gates.contract).toHaveBeenCalledOnce();
  });
});
