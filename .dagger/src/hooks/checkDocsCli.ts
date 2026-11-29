import { execFileSync } from "node:child_process";
import { lstatSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { checkDocs, isLivingDoc } from "../livingDocs.ts";

const [root = "..", manifest] = process.argv.slice(2);
const tracked = manifest
  ? readFileSync(manifest, "utf8")
  : execFileSync("git", ["ls-files", "-z", "--", "*.md"], { cwd: root, encoding: "utf8" });
const files = new Map<string, string>();
for (const path of tracked.split("\0").filter(isLivingDoc)) {
  const absolute = join(root, path);
  if (lstatSync(absolute, { throwIfNoEntry: false })?.isFile()) {
    files.set(path, readFileSync(absolute, "utf8"));
  }
}
const errors = checkDocs(files);
if (errors.length > 0) {
  console.error(errors.join("\n"));
  process.exitCode = 1;
}
