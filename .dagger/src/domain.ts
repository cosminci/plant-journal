export type Component = "backend" | "frontend" | "pipeline";

export const ALL_COMPONENTS: readonly Component[] = ["backend", "frontend", "pipeline"];

export type Selection =
  | { readonly kind: "none" }
  | { readonly kind: "some"; readonly components: readonly Component[] }
  | { readonly kind: "all" };
