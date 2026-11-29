import type { Selection } from "./domain";
import { componentsOf } from "./selection";

type Gate = "backend" | "contract" | "frontend" | "pipeline";

export async function verifySelection(
  selection: Selection,
  run: Record<Gate, () => Promise<string>>,
): Promise<string> {
  const gates = componentsOf(selection).flatMap<Gate>((component) =>
    component === "backend" ? ["backend", "contract"] : [component],
  );
  for (const gate of gates) await run[gate]();
  return gates.length === 0 ? "verify: nothing affected" : `verify: ${gates.join(", ")} ok`;
}
