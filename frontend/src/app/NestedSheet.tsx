import { createSignal } from "solid-js";
import type { Component, JSX } from "solid-js";
import { waitForSheetTransition } from "./SheetTransition";

interface FocusTarget {
  readonly returnFocusId: string;
}

export const createSheetStack = <Editor extends FocusTarget>(
  onClose: () => void,
  escapeBlocked: () => boolean,
) => {
  const [editor, setEditor] = createSignal<Editor>();
  const [closing, setClosing] = createSignal<"editor" | "root">();

  const close = async (target: "editor" | "root") => {
    if (closing() !== undefined) return;
    const current = editor();
    if (target === "editor" && current === undefined) return;
    if (current !== undefined) {
      setClosing("editor");
      await waitForSheetTransition();
      setEditor(undefined);
      if (target === "editor") {
        setClosing(undefined);
        queueMicrotask(() => document.getElementById(current.returnFocusId)?.focus());
        return;
      }
    }
    setClosing("root");
    await waitForSheetTransition();
    onClose();
  };

  return {
    editor,
    setEditor,
    editing: () => editor() !== undefined && closing() !== "editor",
    rootClosing: () => closing() === "root",
    editorClosing: () => closing() === "editor",
    closeEditor: () => void close("editor"),
    closeRoot: () => void close("root"),
    onEscape: (event: KeyboardEvent) => {
      if (event.key !== "Escape" || escapeBlocked()) return;
      event.preventDefault();
      void close(editor() === undefined ? "root" : "editor");
    },
  };
};

export const NestedSheet: Component<{
  readonly label: string;
  readonly closing: boolean;
  readonly covered?: boolean;
  readonly children: JSX.Element;
}> = (props) => (
  <aside
    class="sheet sheet--catalog-editor sheet--entering"
    classList={{ "sheet--closing": props.closing }}
    inert={props.closing || props.covered === true}
    role="dialog"
    aria-modal={props.covered === true ? undefined : "true"}
    aria-label={props.label}
    tabIndex="-1"
    onKeyDown={(event) => {
      if (event.key !== "Tab") return;
      const dialog = event.currentTarget;
      const stops = Array.from(
        dialog.querySelectorAll<HTMLElement>(
          ':is(button, input:not([type="hidden"]), select, textarea, a[href], [tabindex]):not(:disabled, [tabindex^="-"])',
        ),
      );
      const index = stops.findIndex((stop) => stop === document.activeElement);
      if (index >= 0 && (event.shiftKey ? index > 0 : index < stops.length - 1)) return;
      event.preventDefault();
      ((event.shiftKey ? stops.at(-1) : stops[0]) ?? dialog).focus();
    }}
  >
    {props.children}
  </aside>
);
