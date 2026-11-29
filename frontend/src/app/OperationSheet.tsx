import { Show, createSignal, onCleanup, onMount, untrack } from "solid-js";
import type { Component } from "solid-js";
import type * as Journal from "../domain/Journal";
import type { OperationTarget } from "../usecases/JournalCommands";
import { useBackgroundBarrier } from "./BackgroundBarrier";
import { archiveAction, createConfirmation } from "./Confirmation";
import * as Labels from "./JournalLabels";
import { LoadSubstrateMixSheet } from "./LoadSubstrateMixSheet";
import { createSheetStack, NestedSheet } from "./NestedSheet";
import * as Controls from "./OperationControlIds";
import { OperationForm } from "./OperationForm";
import type { DeleteAction } from "./OperationForm";
import { PesticideArchiveConfirmation } from "./PesticideArchiveConfirmation";
import { PesticideEditor } from "./PesticideEditor";
import { SaveSubstrateMixSheet } from "./SaveSubstrateMixSheet";
import { SubstrateComponentArchiveConfirmation } from "./SubstrateComponentArchiveConfirmation";
import { SubstrateComponentEditor } from "./SubstrateComponentEditor";
import { initialSubstrateParts } from "./SubstrateFields";
import "./sheet.css";

export const operationControlId = (target: OperationTarget) =>
  target.kind === "log"
    ? Controls.logOperationControlId(target.plant)
    : Controls.editOperationControlId(target.operation.id);

interface OperationSheetProps {
  readonly target: OperationTarget;
  readonly substrateComponents: readonly Journal.SubstrateComponent[];
  readonly substrateMixes: readonly Journal.SubstrateMix[];
  readonly pesticides: readonly Journal.Pesticide[];
  readonly saveError: string | undefined;
  readonly onSubmit: (details: Journal.OperationDetails, date: Journal.Instant) => Promise<void>;
  readonly onAddSubstrateComponent: (
    data: Journal.SubstrateComponentData,
  ) => Promise<Journal.CatalogAddResult<Journal.SubstrateComponent>>;
  readonly onEditSubstrateComponent: (
    id: Journal.SubstrateComponentId,
    data: Journal.SubstrateComponentData,
  ) => Promise<Journal.SubstrateComponentEditResult>;
  readonly onArchiveSubstrateComponent: (
    id: Journal.SubstrateComponentId,
  ) => Promise<Journal.SubstrateComponentArchiveResult>;
  readonly onAddSubstrateMix: (
    name: Journal.SubstrateMixName,
    maybeNotes: Journal.SubstrateMixNotes | null,
    substrate: Journal.Substrate,
  ) => Promise<Journal.AddSubstrateMixResult>;
  readonly onRequestDeleteSubstrateMix: (mix: Journal.SubstrateMix) => void;
  readonly onAddPesticide: (
    data: Journal.PesticideData,
  ) => Promise<Journal.CatalogAddResult<Journal.Pesticide>>;
  readonly onEditPesticide: (
    id: Journal.PesticideId,
    data: Journal.PesticideData,
  ) => Promise<Journal.PesticideEditResult>;
  readonly onArchivePesticide: (id: Journal.PesticideId) => Promise<Journal.PesticideArchiveResult>;
  readonly onCancel: () => void;
  readonly onDelete?: DeleteAction | undefined;
  readonly deleteConfirming?: boolean | undefined;
}

type SecondarySheet =
  | {
      readonly kind: "substrate";
      readonly component: Journal.SubstrateComponent | undefined;
      readonly returnFocusId: string;
    }
  | {
      readonly kind: "pesticide";
      readonly pesticide: Journal.Pesticide | undefined;
      readonly returnFocusId: string;
    }
  | {
      readonly kind: "saveMix";
      readonly substrate: Journal.Substrate;
      readonly returnFocusId: string;
    }
  | {
      readonly kind: "loadMix";
      readonly returnFocusId: string;
    };

const secondarySheetLabels: Record<SecondarySheet["kind"], string> = {
  substrate: "Substrate component editor",
  pesticide: "Pesticide editor",
  saveMix: "Save substrate mix",
  loadMix: "Load substrate mix",
};

export const OperationSheet: Component<OperationSheetProps> = (props) => {
  let dialog!: HTMLElement;
  const sheets = createSheetStack<SecondarySheet>(() => {
    props.onCancel();
  });
  const pesticideArchive = createConfirmation<Journal.Pesticide>();
  const substrateArchive = createConfirmation<Journal.SubstrateComponent>();
  const initial = () => (props.target.kind === "edit" ? props.target.operation.details : undefined);
  const [parts, setParts] = createSignal(
    untrack(() => {
      const details = initial();
      return details?.kind === "repot"
        ? [...details.substrate]
        : initialSubstrateParts(props.substrateComponents);
    }),
  );
  const returnFocusId = () => operationControlId(props.target);
  useBackgroundBarrier();

  const closeOnEscape = (event: KeyboardEvent) => {
    if (
      event.key !== "Escape" ||
      props.deleteConfirming === true ||
      pesticideArchive.target() !== undefined ||
      substrateArchive.target() !== undefined
    )
      return;
    sheets.closeTop();
  };

  const confirmArchivePesticide = async (
    pesticide: Journal.Pesticide,
  ): Promise<string | undefined> => {
    let result: Journal.PesticideArchiveResult;
    try {
      result = await props.onArchivePesticide(pesticide.id);
    } catch {
      return Labels.pesticideArchiveFailedMessage;
    }
    const message = Labels.pesticideArchiveMessage(result);
    if (message !== undefined) return message;
    pesticideArchive.complete();
    sheets.closeEditor();
    return undefined;
  };

  const confirmArchiveSubstrateComponent = async (
    component: Journal.SubstrateComponent,
  ): Promise<string | undefined> => {
    let result: Journal.SubstrateComponentArchiveResult;
    try {
      result = await props.onArchiveSubstrateComponent(component.id);
    } catch {
      return Labels.substrateComponentArchiveFailedMessage;
    }
    const message = Labels.substrateComponentArchiveMessage(result);
    if (message !== undefined) return message;
    substrateArchive.complete();
    sheets.closeEditor();
    return undefined;
  };

  const editorContent = (current: SecondarySheet) => {
    switch (current.kind) {
      case "substrate":
        return (
          <SubstrateComponentEditor
            component={current.component}
            onAdd={props.onAddSubstrateComponent}
            onEdit={props.onEditSubstrateComponent}
            onArchive={archiveAction(
              current.component,
              Controls.archiveSubstrateComponentControlId,
              substrateArchive,
            )}
            onClose={sheets.closeEditor}
          />
        );
      case "pesticide":
        return (
          <PesticideEditor
            pesticide={current.pesticide}
            onAdd={props.onAddPesticide}
            onEdit={props.onEditPesticide}
            onArchive={archiveAction(
              current.pesticide,
              Controls.archivePesticideControlId,
              pesticideArchive,
            )}
            onClose={sheets.closeEditor}
          />
        );
      case "saveMix":
        return (
          <SaveSubstrateMixSheet
            onSave={(name, maybeNotes) =>
              props.onAddSubstrateMix(name, maybeNotes, current.substrate)
            }
            onClose={sheets.closeEditor}
          />
        );
      case "loadMix":
        return (
          <LoadSubstrateMixSheet
            mixes={props.substrateMixes}
            components={props.substrateComponents}
            onLoad={(mix) => {
              setParts([...mix.substrate]);
              sheets.closeEditor();
            }}
            onRequestDelete={props.onRequestDeleteSubstrateMix}
            onClose={sheets.closeEditor}
          />
        );
    }
  };

  onMount(() => {
    window.addEventListener("keydown", closeOnEscape);
    dialog.focus();
  });

  onCleanup(() => {
    window.removeEventListener("keydown", closeOnEscape);
    document.getElementById(returnFocusId())?.focus();
  });

  return (
    <div
      class="sheet-layer"
      classList={{
        "sheet-layer--editing": sheets.editing(),
      }}
    >
      <div class="sheet-layer__scrim" aria-hidden="true" />
      <aside
        ref={(element) => {
          dialog = element;
        }}
        class="sheet sheet--operation sheet--entering"
        classList={{ "sheet--closing": sheets.rootClosing() }}
        inert={sheets.rootClosing()}
        aria-label="Operation editor"
        aria-modal={sheets.editor() === undefined ? "true" : undefined}
        role="dialog"
        tabIndex="-1"
      >
        <OperationForm
          initial={initial()}
          substrateComponents={props.substrateComponents}
          pesticides={props.pesticides}
          onSubmit={props.onSubmit}
          inactive={sheets.editor() !== undefined}
          onAddSubstrateComponent={() => {
            sheets.setEditor({
              kind: "substrate",
              component: undefined,
              returnFocusId: Controls.addSubstrateComponentControlId,
            });
          }}
          onEditSubstrateComponent={(component, controlId) => {
            sheets.setEditor({ kind: "substrate", component, returnFocusId: controlId });
          }}
          onSaveSubstrateMix={(substrate) => {
            sheets.setEditor({
              kind: "saveMix",
              substrate,
              returnFocusId: Controls.saveSubstrateMixControlId,
            });
          }}
          onLoadSubstrateMix={() => {
            sheets.setEditor({
              kind: "loadMix",
              returnFocusId: Controls.loadSubstrateMixControlId,
            });
          }}
          parts={parts()}
          onParts={setParts}
          onAddPesticide={() => {
            sheets.setEditor({
              kind: "pesticide",
              pesticide: undefined,
              returnFocusId: Controls.addPesticideControlId,
            });
          }}
          onEditPesticide={(pesticide) => {
            sheets.setEditor({
              kind: "pesticide",
              pesticide,
              returnFocusId: Controls.editPesticideControlId(pesticide.id),
            });
          }}
          onCancel={sheets.closeRoot}
          onDelete={props.onDelete}
        />
        <Show when={props.saveError}>
          {(message) => (
            <p class="inline-alert" role="alert">
              {message()}
            </p>
          )}
        </Show>
      </aside>
      <Show keyed when={sheets.editor()}>
        {(current) => (
          <NestedSheet closing={sheets.editorClosing()} label={secondarySheetLabels[current.kind]}>
            {editorContent(current)}
          </NestedSheet>
        )}
      </Show>
      <Show when={pesticideArchive.target()} keyed>
        {(pesticide) => (
          <PesticideArchiveConfirmation
            pesticide={pesticide}
            completed={pesticideArchive.completed()}
            onConfirm={() => confirmArchivePesticide(pesticide)}
            onCancel={pesticideArchive.dismiss}
          />
        )}
      </Show>
      <Show when={substrateArchive.target()} keyed>
        {(component) => (
          <SubstrateComponentArchiveConfirmation
            component={component}
            completed={substrateArchive.completed()}
            onConfirm={() => confirmArchiveSubstrateComponent(component)}
            onCancel={substrateArchive.dismiss}
          />
        )}
      </Show>
    </div>
  );
};
