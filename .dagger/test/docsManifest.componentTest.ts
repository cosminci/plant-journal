import { mkdirSync, rmSync, symlinkSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { checkDocsManifest } from "../src/docsManifest";

const root = join("node_modules", ".docs-manifest-test");
const manifest = join(root, "paths");

beforeEach(() => {
  mkdirSync(root);
});

afterEach(() => {
  rmSync(root, { force: true, recursive: true });
});

describe("checkDocsManifest", () => {
  it("should ignore deleted paths, links, directories and non-living documents", () => {
    mkdirSync(join(root, "ci/specs/dir.md"), { recursive: true });
    mkdirSync(join(root, "contract"));
    writeFileSync(join(root, "README.md"), "# Journal\n");
    writeFileSync(join(root, "contract/notes.md"), "[Bad](.dagger/src/index.ts)\n");
    symlinkSync("../../contract/notes.md", join(root, "ci/specs/link.md"));
    writeFileSync(
      manifest,
      "README.md\0contract/notes.md\0ci/specs/missing.md\0ci/specs/dir.md\0ci/specs/link.md\0",
    );
    const report = vi.fn();
    expect(checkDocsManifest(root, manifest, report)).toBe(0);
    expect(report).not.toHaveBeenCalled();
  });

  it("should fail and report the invalid link in a living document", () => {
    writeFileSync(join(root, "README.md"), "[Bad](.dagger/src/index.ts)\n");
    writeFileSync(manifest, "README.md\0");
    const report = vi.fn();
    expect(checkDocsManifest(root, manifest, report)).toBe(1);
    expect(report).toHaveBeenCalledWith(expect.stringContaining(".dagger/src/index.ts"));
  });
});
