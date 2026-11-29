import { Show, onMount } from "solid-js";
import type { Component, JSX } from "solid-js";
import "./catalog-editor.css";

export interface ArchiveAction {
  readonly controlId: string;
  readonly onClick: () => void;
}

interface CatalogPanelProps {
  readonly id?: string;
  readonly title: string;
  readonly label: string;
  readonly collapseLabel: string;
  readonly onClose: () => void;
  readonly children: JSX.Element;
}

export const CatalogPanel: Component<CatalogPanelProps> = (props) => {
  let panel!: HTMLElement;
  onMount(() => {
    panel.focus();
  });
  return (
    <section
      id={props.id}
      ref={(element) => {
        panel = element;
      }}
      class="catalog-editor"
      aria-label={props.label}
      tabIndex="-1"
    >
      <header class="catalog-editor__header">
        <h2>{props.title}</h2>
        <button
          class="icon-action sheet-collapse"
          type="button"
          aria-label={props.collapseLabel}
          onClick={() => {
            props.onClose();
          }}
        >
          <span class="sheet-collapse__icon" aria-hidden="true" />
        </button>
      </header>
      {props.children}
    </section>
  );
};

interface CatalogEditorProps extends CatalogPanelProps {
  readonly archived?: boolean;
  readonly archive?: ArchiveAction | undefined;
  readonly error: string | undefined;
  readonly submitting: boolean;
  readonly onSave: () => Promise<void>;
}

export const CatalogEditor: Component<CatalogEditorProps> = (props) => (
  <CatalogPanel
    title={props.title}
    label={props.label}
    collapseLabel={props.collapseLabel}
    onClose={props.onClose}
  >
    <form
      class="catalog-editor__form"
      aria-label={props.label}
      onSubmit={(event) => {
        event.preventDefault();
        void props.onSave();
      }}
    >
      {props.children}
      <Show when={props.error}>{(message) => <p role="alert">{message()}</p>}</Show>
      <Show
        when={props.archived !== true}
        fallback={<p class="catalog-editor__archived-status">Archived</p>}
      >
        <footer class="catalog-editor__actions">
          <Show when={props.archive}>
            {(archive) => (
              <button
                id={archive().controlId}
                class="catalog-editor__archive"
                type="button"
                onClick={archive().onClick}
              >
                Archive
              </button>
            )}
          </Show>
          <button class="primary-action" type="submit" disabled={props.submitting}>
            {props.submitting ? "Saving…" : "Save"}
          </button>
        </footer>
      </Show>
    </form>
  </CatalogPanel>
);
