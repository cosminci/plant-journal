import type { Component, Selection } from "./domain";
import { ALL_COMPONENTS } from "./domain";
import { isLivingDoc } from "./livingDocs";

export function parseChangedPaths(raw: string): readonly string[] {
  return raw.split("\0").filter((path) => path !== "");
}

export function componentsForPath(path: string): readonly Component[] {
  if (
    path === "dagger.toml" ||
    path === "dagger.lock" ||
    path === ".dagger/src/buildEnv.ts" ||
    path.startsWith(".dagger/src/hooks/")
  )
    return ALL_COMPONENTS;
  if (isLivingDoc(path)) return ["pipeline"];
  if (path.startsWith("contract/")) return ["backend", "frontend"];
  if (path.startsWith("backend/")) return ["backend"];
  if (path.startsWith("frontend/")) return ["frontend"];
  if (
    path === ".mise.toml" ||
    path === "containers/plant-journal/Dockerfile" ||
    path.startsWith(".dagger/") ||
    path.startsWith("scripts/") ||
    path.startsWith(".githooks/") ||
    path.startsWith(".github/workflows/")
  )
    return ["pipeline"];
  return [];
}

export function selectAffected(changedPaths: readonly string[]): Selection {
  const affected = new Set<Component>();
  for (const path of changedPaths) {
    for (const component of componentsForPath(path)) {
      affected.add(component);
    }
  }
  if (affected.size === 0) return { kind: "none" };
  if (affected.size === ALL_COMPONENTS.length) return { kind: "all" };
  return {
    kind: "some",
    components: ALL_COMPONENTS.filter((component) => affected.has(component)),
  };
}

export function componentsOf(selection: Selection): readonly Component[] {
  switch (selection.kind) {
    case "none":
      return [];
    case "all":
      return ALL_COMPONENTS;
    case "some":
      return selection.components;
  }
}

export function describeSelection(selection: Selection): string {
  return componentsOf(selection).join(",") || "none";
}

export async function resolveSelection(
  all: boolean,
  changedPaths: () => Promise<string>,
): Promise<Selection> {
  return all ? { kind: "all" } : selectAffected(parseChangedPaths(await changedPaths()));
}
