import { For, createSignal, untrack } from "solid-js";
import type { Component } from "solid-js";
import * as Journal from "../domain/Journal";
import { CatalogEditor, type ArchiveAction } from "./CatalogEditor";
import { pesticideTypeLabels } from "./JournalLabels";

interface PesticideEditorProps {
  readonly pesticide: Journal.Pesticide | undefined;
  readonly onAdd: (
    data: Journal.PesticideData,
  ) => Promise<Journal.CatalogAddResult<Journal.Pesticide>>;
  readonly onEdit: (
    id: Journal.Pesticide["id"],
    data: Journal.PesticideData,
  ) => Promise<Journal.PesticideEditResult>;
  readonly onArchive?: ArchiveAction | undefined;
  readonly onClose: () => void;
}

export const PesticideEditor: Component<PesticideEditorProps> = (props) => {
  const initial = untrack(() => props.pesticide);
  const [name, setName] = createSignal<string>(initial?.data.name ?? "");
  const [type, setType] = createSignal<Journal.PesticideType>(initial?.data.type ?? "fungicide");
  const [info, setInfo] = createSignal(initial?.data.maybeInfo ?? "");
  const [error, setError] = createSignal<string>();
  const [submitting, setSubmitting] = createSignal(false);

  const save = async (): Promise<void> => {
    const trimmedName = name().trim();
    if (trimmedName === "") {
      setError("Enter a pesticide name.");
      return;
    }
    const trimmedInfo = info().trim();
    const data = {
      name: Journal.parsePesticideName(trimmedName),
      type: type(),
      maybeInfo: trimmedInfo === "" ? null : Journal.parsePesticideInfo(trimmedInfo),
    };
    setSubmitting(true);
    try {
      const request =
        props.pesticide === undefined ? props.onAdd(data) : props.onEdit(props.pesticide.id, data);
      const result = await request;
      if (result.kind === "added" || result.kind === "edited") {
        props.onClose();
        return;
      }
      const errors = {
        pesticideMissing: "This pesticide no longer exists.",
        pesticideArchived: "This pesticide is archived and can no longer be edited.",
        addFailed: "The pesticide could not be saved.",
        editFailed: "The pesticide could not be saved.",
      } satisfies Record<typeof result.kind, string>;
      setError(errors[result.kind]);
    } finally {
      setSubmitting(false);
    }
  };

  const archived = () => props.pesticide?.status === "archived";

  return (
    <CatalogEditor
      title={initial === undefined ? "Add pesticide" : "Edit pesticide"}
      label={initial === undefined ? "Add pesticide" : `Edit ${initial.data.name}`}
      collapseLabel="Collapse pesticide editor"
      onClose={props.onClose}
      onSave={save}
      error={error()}
      submitting={submitting()}
      archived={archived()}
      archive={props.onArchive}
    >
      <label class="field">
        <span>Name</span>
        <input
          aria-label="Name"
          type="text"
          value={name()}
          disabled={archived()}
          onInput={(event) => {
            setName(event.currentTarget.value);
          }}
        />
      </label>
      <label class="field">
        <span>Type</span>
        <select
          aria-label="Type"
          value={type()}
          disabled={archived()}
          onChange={(event) => {
            setType(event.currentTarget.value as Journal.PesticideType);
          }}
        >
          <For each={Journal.pesticideTypes}>
            {(value) => <option value={value}>{pesticideTypeLabels[value]}</option>}
          </For>
        </select>
      </label>
      <label class="field">
        <span>Info</span>
        <textarea
          aria-label="Info"
          rows="10"
          value={info()}
          disabled={archived()}
          onInput={(event) => {
            setInfo(event.currentTarget.value);
          }}
        />
      </label>
    </CatalogEditor>
  );
};
