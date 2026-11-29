import { lstatSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { checkDocs, isLivingDoc } from "./livingDocs.ts";

export function checkDocsManifest(
  root: string,
  manifest: string,
  report: (errors: string) => void,
): number {
  const files = new Map<string, string>();
  for (const path of readFileSync(manifest, "utf8").split("\0").filter(isLivingDoc)) {
    const absolute = join(root, path);
    if (lstatSync(absolute, { throwIfNoEntry: false })?.isFile()) {
      files.set(path, readFileSync(absolute, "utf8"));
    }
  }
  const errors = checkDocs(files);
  if (errors.length === 0) return 0;
  report(errors.join("\n"));
  return 1;
}
