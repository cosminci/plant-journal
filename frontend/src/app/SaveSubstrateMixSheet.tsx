import { createSignal } from "solid-js";
import type { Component } from "solid-js";
import * as Journal from "../domain/Journal";
import { CatalogEditor } from "./CatalogEditor";

interface SaveSubstrateMixSheetProps {
  readonly onSave: (
    name: Journal.SubstrateMixName,
    maybeNotes: Journal.SubstrateMixNotes | null,
  ) => Promise<Journal.AddSubstrateMixResult>;
  readonly onClose: () => void;
}

export const SaveSubstrateMixSheet: Component<SaveSubstrateMixSheetProps> = (props) => {
  const [name, setName] = createSignal("");
  const [notes, setNotes] = createSignal("");
  const [error, setError] = createSignal<string>();
  const [submitting, setSubmitting] = createSignal(false);

  const save = async (): Promise<void> => {
    const trimmedName = name().trim();
    if (trimmedName === "") {
      setError("Enter a name for this mix.");
      return;
    }
    const trimmedNotes = notes().trim();
    setSubmitting(true);
    try {
      const result = await props.onSave(
        Journal.parseSubstrateMixName(trimmedName),
        trimmedNotes === "" ? null : Journal.parseSubstrateMixNotes(trimmedNotes),
      );
      if (result.kind === "added") {
        props.onClose();
        return;
      }
      const errors = {
        duplicateSubstrate: "A mix with these exact components and shares is already saved.",
        addFailed: "The mix could not be saved.",
      } satisfies Record<typeof result.kind, string>;
      setError(errors[result.kind]);
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <CatalogEditor
      title="Save substrate mix"
      label="Save substrate mix"
      collapseLabel="Collapse save mix editor"
      onClose={props.onClose}
      onSave={save}
      error={error()}
      submitting={submitting()}
    >
      <label class="field">
        <span>Name</span>
        <input
          aria-label="Name"
          type="text"
          value={name()}
          onInput={(event) => {
            setName(event.currentTarget.value);
          }}
        />
      </label>
      <label class="field">
        <span>Notes</span>
        <textarea
          aria-label="Notes"
          rows="10"
          value={notes()}
          onInput={(event) => {
            setNotes(event.currentTarget.value);
          }}
        />
      </label>
    </CatalogEditor>
  );
};
