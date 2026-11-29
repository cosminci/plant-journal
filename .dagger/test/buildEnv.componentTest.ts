import { describe, expect, it } from "vitest";
import { WORKSPACE_IGNORE } from "../src/buildEnv";

describe("build environment", () => {
  it("should exclude local data and agent artifacts without excluding Git metadata", () => {
    expect(WORKSPACE_IGNORE).toContain(".local");
    expect(WORKSPACE_IGNORE).toContain(".agent-work");
    expect(WORKSPACE_IGNORE).not.toContain(".git");
  });
});
