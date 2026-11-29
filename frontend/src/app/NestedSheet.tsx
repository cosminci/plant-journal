import { createSignal } from "solid-js";
import type { Component, JSX } from "solid-js";
import { waitForSheetTransition } from "./SheetTransition";

interface FocusTarget {
  readonly returnFocusId: string;
}

export const createSheetStack = <Editor extends FocusTarget>(onClose: () => void) => {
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
    closeTop: () => void close(editor() === undefined ? "root" : "editor"),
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
  >
    {props.children}
  </aside>
);
