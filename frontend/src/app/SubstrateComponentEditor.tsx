import { createSignal, untrack } from "solid-js";
import type { Component } from "solid-js";
import * as Journal from "../domain/Journal";
import { CatalogEditor, type ArchiveAction } from "./CatalogEditor";

interface SubstrateComponentEditorProps {
  readonly component: Journal.SubstrateComponent | undefined;
  readonly onAdd: (
    data: Journal.SubstrateComponentData,
  ) => Promise<Journal.CatalogAddResult<Journal.SubstrateComponent>>;
  readonly onEdit: (
    id: Journal.SubstrateComponent["id"],
    data: Journal.SubstrateComponentData,
  ) => Promise<Journal.SubstrateComponentEditResult>;
  readonly onArchive?: ArchiveAction | undefined;
  readonly onClose: () => void;
}

export const SubstrateComponentEditor: Component<SubstrateComponentEditorProps> = (props) => {
  const initial = untrack(() => props.component);
  const [name, setName] = createSignal<string>(initial?.data.name ?? "");
  const [info, setInfo] = createSignal(initial?.data.maybeInfo ?? "");
  const [error, setError] = createSignal<string>();
  const [submitting, setSubmitting] = createSignal(false);

  const finish = (
    result:
      Journal.CatalogAddResult<Journal.SubstrateComponent> | Journal.SubstrateComponentEditResult,
  ) => {
    switch (result.kind) {
      case "added":
      case "edited":
        props.onClose();
        return;
      case "componentMissing":
        setError("This substrate component no longer exists.");
        return;
      case "componentArchived":
        setError("This substrate component is archived and can no longer be edited.");
        return;
      case "addFailed":
      case "editFailed":
        setError("The substrate component could not be saved.");
    }
  };

  const save = async (): Promise<void> => {
    const trimmedName = name().trim();
    if (trimmedName === "") {
      setError("Enter a component name.");
      return;
    }
    const trimmedInfo = info().trim();
    const data = {
      name: Journal.parseSubstrateComponentName(trimmedName),
      maybeInfo: trimmedInfo === "" ? null : Journal.parseSubstrateComponentInfo(trimmedInfo),
    };
    setSubmitting(true);
    try {
      const result =
        props.component === undefined
          ? await props.onAdd(data)
          : await props.onEdit(props.component.id, data);
      finish(result);
    } finally {
      setSubmitting(false);
    }
  };

  const archived = () => props.component?.status === "archived";

  return (
    <CatalogEditor
      title={initial === undefined ? "Add substrate component" : "Edit substrate component"}
      label={initial === undefined ? "Add substrate component" : `Edit ${initial.data.name}`}
      collapseLabel="Collapse substrate editor"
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
