import { describe, expect, it, vi } from "vitest";
import * as Selection from "../src/selection";

describe("parseChangedPaths", () => {
  it("should preserve punctuation and whitespace in Git paths", () => {
    expect(Selection.parseChangedPaths("backend/a.scala\0frontend/b,\n.ts \0")).toEqual([
      "backend/a.scala",
      "frontend/b,\n.ts ",
    ]);
  });
});

describe("componentsForPath", () => {
  it("should map a contract path to both app components", () => {
    expect(Selection.componentsForPath("contract/openapi.yaml")).toEqual(["backend", "frontend"]);
  });
  it("should map a backend path to backend", () => {
    expect(Selection.componentsForPath("backend/build.sbt")).toEqual(["backend"]);
  });
  it("should map a frontend path to frontend", () => {
    expect(Selection.componentsForPath("frontend/package.json")).toEqual(["frontend"]);
  });
  it.each([
    ".dagger/src/index.ts",
    ".mise.toml",
    "containers/plant-journal/Dockerfile",
    ".github/workflows/build.yml",
    ".github/workflows/release.yml",
    ".githooks/pre-push",
    "scripts/local.py",
  ])("should select the pipeline for %s", (path) => {
    expect(Selection.componentsForPath(path)).toEqual(["pipeline"]);
  });
  it.each([
    ".dagger/src/buildEnv.ts",
    ".dagger/src/hooks/backend.ts",
    ".dagger/src/hooks/cache.ts",
    ".dagger/src/hooks/contract.ts",
    ".dagger/src/hooks/frontend.ts",
    ".dagger/src/hooks/image.ts",
    "dagger.lock",
    "dagger.toml",
  ])("should select all components for %s", (path) => {
    expect(Selection.selectAffected([path])).toEqual({ kind: "all" });
  });
  it("should map an unrelated path to nothing", () => {
    expect(Selection.componentsForPath("specs/changes/active/proposal.md")).toEqual([]);
  });
});

describe("selectAffected", () => {
  it("should return none when nothing relevant changed", () => {
    expect(Selection.selectAffected(["LICENSE"])).toEqual({ kind: "none" });
  });
  it("should run only the pipeline for living-doc changes", () => {
    expect(
      Selection.selectAffected(["README.md", "backend/README.md", "ci/specs/design.md"]),
    ).toEqual({
      kind: "some",
      components: ["pipeline"],
    });
  });
  it("should return a single component", () => {
    expect(Selection.selectAffected(["frontend/x.ts"])).toEqual({
      kind: "some",
      components: ["frontend"],
    });
  });
  it("should return a subset for the two app components", () => {
    expect(Selection.selectAffected(["backend/x.scala", "frontend/y.ts"])).toEqual({
      kind: "some",
      components: ["backend", "frontend"],
    });
  });
  it("should collapse to all when every component is affected", () => {
    expect(Selection.selectAffected(["backend/x.scala", "frontend/y.ts", ".dagger/z.ts"])).toEqual({
      kind: "all",
    });
  });
  it("should treat a contract change as affecting both app components", () => {
    expect(Selection.selectAffected(["contract/openapi.yaml"])).toEqual({
      kind: "some",
      components: ["backend", "frontend"],
    });
  });
});

describe("componentsOf", () => {
  it("should expand none", () => {
    expect(Selection.componentsOf({ kind: "none" })).toEqual([]);
  });
  it("should expand all", () => {
    expect(Selection.componentsOf({ kind: "all" })).toEqual(["backend", "frontend", "pipeline"]);
  });
  it("should expand some", () => {
    expect(Selection.componentsOf({ kind: "some", components: ["backend"] })).toEqual(["backend"]);
  });
});

describe("describeSelection", () => {
  it("should describe an empty selection", () => {
    expect(Selection.describeSelection({ kind: "none" })).toBe("none");
  });
  it("should describe selected components in gate order", () => {
    expect(Selection.describeSelection({ kind: "all" })).toBe("backend,frontend,pipeline");
  });
});

describe("resolveSelection", () => {
  it("should skip Git when all components were requested", async () => {
    const changedPaths = vi.fn<() => Promise<string>>();
    await expect(Selection.resolveSelection(true, changedPaths)).resolves.toEqual({ kind: "all" });
    expect(changedPaths).not.toHaveBeenCalled();
  });
  it("should use Git output otherwise", async () => {
    await expect(
      Selection.resolveSelection(false, () => Promise.resolve("backend/a.scala\0")),
    ).resolves.toEqual({ kind: "some", components: ["backend"] });
  });
});
