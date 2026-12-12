import {
  Match,
  Show,
  Switch,
  createEffect,
  createMemo,
  createSignal,
  onCleanup,
  onMount,
  untrack,
} from "solid-js";
import type { Component } from "solid-js";
import type * as Journal from "../domain/Journal";
import type { OperationClient } from "../domain/Operation";
import type { PesticideClient } from "../domain/PesticideCatalog";
import type { PlantClient } from "../domain/Plant";
import type { PlantPhotoClient } from "../domain/PlantPhoto";
import type { PlantAttentionFeed } from "../domain/PlantAttention";
import type { SubstrateClient } from "../domain/SubstrateCatalog";
import { createJournalEditor, type OperationTarget } from "../usecases/JournalEditor";
import * as Loader from "../usecases/JournalLoader";
import { ArchiveConfirmation } from "./ArchiveConfirmation";
import { createAttentionFeed } from "./AttentionFeed";
import { createConfirmation } from "./Confirmation";
import { PlantPhotosSheet } from "./PlantPhotosSheet";
import { DeleteOperationConfirmation } from "./DeleteOperationConfirmation";
import { DeleteSubstrateMixConfirmation } from "./DeleteSubstrateMixConfirmation";
import { JournalHeader } from "./JournalHeader";
import { JournalList } from "./JournalList";
import { displayJournalUpdate } from "./JournalTransition";
import * as Controls from "./ControlIds";
import type { OperationHistoryChange } from "./OperationHistory";
import { OperationSheet } from "./OperationSheet";
import { filterHistoriesBySearch } from "./PlantSearch";
import { createPesticideCatalogController } from "./PesticideCatalogController";
import { PlantSheet, type PlantTarget } from "./PlantSheet";
import { createSubstrateCatalogController } from "./SubstrateCatalogController";
import "./app.css";

interface AppProps {
  readonly plants: PlantClient;
  readonly operations: OperationClient;
  readonly attention: PlantAttentionFeed;
  readonly substrates: SubstrateClient;
  readonly pesticideCatalog: PesticideClient;
  readonly photos: PlantPhotoClient;
}

type ViewState = "loading" | "failed" | "loaded";
type PlantView = "garden" | "cemetery";
interface Editor<T> {
  readonly target: T;
  readonly error?: string;
}

const setMatchingEditorError =
  <T,>(target: T, error: string) =>
  (current: Editor<T> | undefined): Editor<T> | undefined =>
    current?.target === target ? { target, error } : current;

const operationSaveErrors = {
  plantArchived: "This plant is archived; new operations cannot be added.",
  loggingFailed: "The operation could not be saved.",
  operationMissing: "This operation no longer exists.",
  operationTypeMismatch: "The operation type cannot be changed.",
  editFailed: "The operation could not be saved.",
} satisfies Record<
  Exclude<
    Journal.LogOperationResult["kind"] | Journal.EditOperationResult["kind"],
    "logged" | "edited"
  >,
  string
>;

const readViewFromUrl = (): PlantView =>
  new URLSearchParams(window.location.search).get("view") === "cemetery" ? "cemetery" : "garden";

export const App: Component<AppProps> = (props) => {
  const [view, setView] = createSignal<ViewState>("loading");
  const [gardenHistories, setGardenHistories] = createSignal<readonly Loader.GardenHistory[]>([]);
  const [cemeteryHistories, setCemeteryHistories] = createSignal<readonly Loader.CemeteryHistory[]>(
    [],
  );
  const [cemeteryCount, setCemeteryCount] = createSignal(0);
  const [selected, setSelected] = createSignal<PlantView>(readViewFromUrl());
  const [searchQuery, setSearchQuery] = createSignal("");
  const [ready, setReady] = createSignal(false);
  const archive = createConfirmation<Journal.Plant>();
  const [photosTarget, setPhotosTarget] = createSignal<Journal.Plant>();
  const [substrateComponents, setSubstrateComponents] = createSignal<
    readonly Journal.SubstrateComponent[]
  >([]);
  const [substrateMixes, setSubstrateMixes] = createSignal<readonly Journal.SubstrateMix[]>([]);
  const deleteMix = createConfirmation<Journal.SubstrateMix>();
  const [pesticides, setPesticides] = createSignal<readonly Journal.Pesticide[]>([]);
  const [operationEditor, setOperationEditor] = createSignal<Editor<OperationTarget>>();
  const formTarget = () => operationEditor()?.target;
  const [plantEditor, setPlantEditor] = createSignal<Editor<PlantTarget>>();
  const plantTarget = () => plantEditor()?.target;
  const deleteOperation = createConfirmation<Journal.Operation>();
  const [plantSheetCompleted, setPlantSheetCompleted] = createSignal(false);
  const [creationReloadFailed, setCreationReloadFailed] = createSignal(false);
  const [operationChange, setOperationChange] = createSignal<OperationHistoryChange>();
  let initialViewLoaded = false;

  const attentionFeed = createAttentionFeed(
    createMemo(() => props.attention),
    gardenHistories,
    () => loader.activeIds(),
    () => setView("failed"),
  );

  const histories = () =>
    selected() === "garden" ? attentionFeed.orderedGardenHistories() : cemeteryHistories();

  const filteredHistories = createMemo(() => filterHistoriesBySearch(histories(), searchQuery()));

  const emptyMessage = createMemo(() =>
    searchQuery().trim() !== "" && filteredHistories().length === 0
      ? "No plants match your search."
      : undefined,
  );

  const loader = Loader.createJournalLoader(props, {
    histories: () => untrack(gardenHistories),
    attention: attentionFeed.attentionProjection,
    recentlyArchived: () => attentionFeed.recentlyArchived,
    catalogs: ({ components, mixes, pesticides: loadedPesticides }) => {
      setSubstrateComponents(components);
      setSubstrateMixes(mixes);
      setPesticides(loadedPesticides);
    },
    publish: (result) => {
      switch (result.kind) {
        case "failed":
          setView("failed");
          break;
        case "garden":
          setGardenHistories(result.histories);
          setCemeteryCount(result.archivedCount);
          setReady(true);
          setView("loaded");
          break;
        case "cemetery":
          setCemeteryHistories(result.histories);
          setCemeteryCount(result.histories.length);
          setView("loaded");
          break;
      }
    },
  });
  const loadJournal = (animate = false) =>
    loader.loadGarden((display) =>
      displayJournalUpdate(animate && untrack(formTarget) === undefined, display),
    );
  const openCemetery = () => {
    setView("loading");
    void loader.loadCemetery();
  };

  const refreshCurrentView = (animate: boolean): Promise<void> =>
    selected() === "garden" ? loadJournal(animate) : loader.loadCemetery();
  const editor = createJournalEditor(props, loadJournal, refreshCurrentView);

  const selectView = (next: PlantView, updateUrl = true) => {
    setSearchQuery("");
    if (updateUrl) {
      const url = new URL(window.location.href);
      if (next === "cemetery") url.searchParams.set("view", "cemetery");
      else url.searchParams.delete("view");
      if (url.href !== window.location.href)
        window.history.pushState(window.history.state, "", url);
    }
    if (next === "garden") {
      loader.ignorePendingLoadResults();
      setSelected("garden");
      setView("loaded");
    } else if (selected() !== "cemetery" || view() !== "loaded") {
      setSelected("cemetery");
      openCemetery();
    }
  };

  const confirmArchive = async (plant: Journal.Plant) => {
    const result = await editor.archivePlant(plant.id, () => {
      attentionFeed.markRecentlyArchived(plant.id);
      setPlantEditor(undefined);
    });
    if (result.kind === "plantMissing") return "This plant no longer exists.";
    if (result.kind === "alreadyArchived") return "This plant was already archived.";
    if (result.kind === "archiveFailed") return "The plant could not be archived.";
    archive.complete();
    return undefined;
  };

  const saveDormancy = async (plant: Journal.PlantId, edit: Journal.DormancyEdit) => {
    const result = await editor.editDormancy(plant, edit);
    if (result.kind === "edited") {
      setGardenHistories((entries) =>
        entries.map((entry) =>
          entry.plant.id === plant ? { ...entry, periods: result.periods } : entry,
        ),
      );
    }
    return result;
  };

  const plantSaveErrors = {
    unknownComponent: "Choose known substrate components.",
    catalogReadFailed: "The substrate catalog could not be read. Try again.",
    plantMissing: "This plant no longer exists.",
    plantArchived: "This plant is archived and can no longer be edited.",
    createFailed: "The plant could not be saved.",
    editFailed: "The plant could not be saved.",
  } satisfies Record<
    Exclude<
      Journal.CreatePlantResult["kind"] | Journal.EditPlantResult["kind"],
      "created" | "edited"
    >,
    string
  >;

  const createNewPlant = async (target: PlantTarget, details: Journal.NewPlantDetails) => {
    setPlantEditor({ target });
    const result = await editor.createPlant(details, () => {
      setPlantSheetCompleted(true);
      setPlantEditor(undefined);
      selectView("garden");
      setCreationReloadFailed(false);
    });
    if (result.kind !== "created") {
      setPlantEditor(setMatchingEditorError<PlantTarget>(target, plantSaveErrors[result.kind]));
      return;
    }
    if (view() === "failed") setCreationReloadFailed(true);
    document.getElementById(Controls.gardenToggleControlId)?.focus();
  };

  const editExistingPlant = async (
    target: Extract<PlantTarget, { kind: "edit" }>,
    details: Journal.NewPlantDetails,
  ) => {
    setPlantEditor({ target });
    const result = await editor.editPlant(target.plant.id, details, () => {
      setPlantEditor(undefined);
    });
    if (result.kind !== "edited") {
      setPlantEditor(setMatchingEditorError<PlantTarget>(target, plantSaveErrors[result.kind]));
      return;
    }
    document.getElementById(Controls.buildEditPlantControlId(target.plant.id))?.focus();
  };

  const saveOperation = async (
    target: OperationTarget,
    details: Journal.OperationDetails,
    date: Journal.Instant,
  ) => {
    const result = await editor.saveOperation(target, details, date, () => {
      if (untrack(formTarget) === target) setOperationEditor(undefined);
    });
    if (result.kind !== "logged" && result.kind !== "edited") {
      setOperationEditor(setMatchingEditorError(target, operationSaveErrors[result.kind]));
      return;
    }
    setOperationChange(result.kind === "edited" ? result : { kind: "logged" });
    if (formTarget() === undefined)
      document.getElementById(Controls.resolveOperationControlId(target))?.focus();
  };

  const confirmDelete = async (operation: Journal.Operation) => {
    const result = await editor.deleteOperation(operation.id, () => {
      deleteOperation.complete();
      setOperationEditor(undefined);
    });
    if (result.kind === "operationMissing") return "This operation no longer exists.";
    if (result.kind === "cannotDeleteLatestRepot")
      return "This is the plant's current repot and cannot be deleted.";
    if (result.kind === "deleteFailed") return "The operation could not be deleted.";
    setOperationChange({ kind: "deleted" });
    document.getElementById(Controls.buildLogOperationControlId(operation.plant))?.focus();
    return undefined;
  };

  const substratesClient = createMemo(() => props.substrates);
  const pesticideCatalogClient = createMemo(() => props.pesticideCatalog);
  const substrateCatalog = createSubstrateCatalogController(
    substratesClient,
    setSubstrateComponents,
    setSubstrateMixes,
  );
  const {
    addSubstrateComponent,
    editSubstrateComponent,
    archiveSubstrateComponent,
    addSubstrateMix,
  } = substrateCatalog;
  const pesticideCatalog = createPesticideCatalogController(pesticideCatalogClient, setPesticides);
  const { add: addPesticide, edit: editPesticide, archive: archivePesticide } = pesticideCatalog;

  const requestDeleteMix = deleteMix.request;

  const confirmDeleteSubstrateMix = async (mix: Journal.SubstrateMix) => {
    const message = await substrateCatalog.deleteSubstrateMix(mix);
    if (message !== undefined) return message;
    deleteMix.complete();
    return undefined;
  };

  createEffect(() => {
    if (!ready() || initialViewLoaded) return;
    initialViewLoaded = true;
    if (selected() === "cemetery") {
      openCemetery();
    }
  });

  onMount(() => {
    const navigate = () => {
      selectView(readViewFromUrl(), false);
    };
    window.addEventListener("popstate", navigate);
    onCleanup(() => {
      window.removeEventListener("popstate", navigate);
    });
    void loadJournal();
  });

  return (
    <main>
      <JournalHeader
        loaded={ready()}
        gardenCount={gardenHistories().length}
        cemeteryCount={cemeteryCount()}
        selected={selected()}
        connectionState={attentionFeed.connectionState()}
        lastUpdateAt={attentionFeed.lastUpdateAt()}
        searchQuery={searchQuery()}
        onSelect={selectView}
        onAddPlant={() => {
          setPlantSheetCompleted(false);
          setPlantEditor({ target: { kind: "add" } });
        }}
        onSearchQuery={setSearchQuery}
      />
      <Switch>
        <Match when={view() === "loading"}>
          <p class="page-state">Loading your journal…</p>
        </Match>
        <Match when={view() === "failed"}>
          <p class="page-state page-state--error" role="alert">
            {creationReloadFailed()
              ? "Plant was saved, but the garden could not be loaded."
              : "The journal could not be loaded."}
          </p>
        </Match>
        <Match when={view() === "loaded"}>
          <JournalList
            view={selected()}
            histories={filteredHistories()}
            emptyMessage={emptyMessage()}
            attentionProjection={attentionFeed.attentionProjection()}
            substrateComponents={substrateComponents()}
            pesticides={pesticides()}
            getOperations={(plant, window) => props.operations.getOperations(plant, window)}
            operationChange={operationChange()}
            onViewPhotos={(plant) => {
              setPhotosTarget(plant);
            }}
            onLog={(plant) => {
              setOperationEditor({ target: { kind: "log", plant } });
            }}
            onEditPlant={(plant) => {
              setPlantEditor({ target: { kind: "edit", plant } });
            }}
            onEdit={(operation) => {
              setOperationEditor({ target: { kind: "edit", operation } });
            }}
          />
        </Match>
      </Switch>
      <Show when={plantTarget()} keyed>
        {(target) => (
          <PlantSheet
            target={target}
            components={substrateComponents()}
            substrateMixes={substrateMixes()}
            saveError={plantEditor()?.error}
            completed={plantSheetCompleted()}
            dormancy={(() => {
              if (target.kind !== "edit") return undefined;
              const maybeGardenHistory = gardenHistories().find(
                (history) => history.plant.id === target.plant.id,
              );
              return (
                maybeGardenHistory && {
                  periods: maybeGardenHistory.periods,
                  onSave: (edit: Journal.DormancyEdit) => saveDormancy(target.plant.id, edit),
                }
              );
            })()}
            archive={
              target.kind === "edit"
                ? {
                    id: Controls.buildArchivePlantControlId(target.plant.id),
                    request: () => {
                      archive.request(target.plant);
                    },
                  }
                : undefined
            }
            archiveConfirming={archive.target() !== undefined}
            onSubmit={(details) =>
              target.kind === "add"
                ? createNewPlant(target, details)
                : editExistingPlant(target, details)
            }
            onAddComponent={addSubstrateComponent}
            onEditComponent={editSubstrateComponent}
            onArchiveComponent={archiveSubstrateComponent}
            onAddSubstrateMix={addSubstrateMix}
            onRequestDeleteSubstrateMix={requestDeleteMix}
            onCancel={() => {
              setPlantEditor(undefined);
            }}
            deleteMixConfirming={deleteMix.target() !== undefined}
          />
        )}
      </Show>
      <Show when={formTarget()} keyed>
        {(target) => (
          <OperationSheet
            target={target}
            substrateComponents={substrateComponents()}
            substrateMixes={substrateMixes()}
            pesticides={pesticides()}
            saveError={operationEditor()?.error}
            onSubmit={(details, date) => saveOperation(target, details, date)}
            onAddSubstrateComponent={addSubstrateComponent}
            onEditSubstrateComponent={editSubstrateComponent}
            onArchiveSubstrateComponent={archiveSubstrateComponent}
            onAddSubstrateMix={addSubstrateMix}
            onRequestDeleteSubstrateMix={requestDeleteMix}
            onAddPesticide={addPesticide}
            onEditPesticide={editPesticide}
            onArchivePesticide={archivePesticide}
            onCancel={() => {
              setOperationEditor(undefined);
            }}
            onDelete={
              target.kind === "edit"
                ? {
                    controlId: Controls.buildDeleteOperationControlId(target.operation.id),
                    onClick: () => {
                      deleteOperation.request(target.operation);
                    },
                  }
                : undefined
            }
            deleteConfirming={
              deleteOperation.target() !== undefined || deleteMix.target() !== undefined
            }
          />
        )}
      </Show>
      <Show when={archive.target()} keyed>
        {(plant) => (
          <ArchiveConfirmation
            plant={plant}
            completed={archive.completed()}
            onConfirm={() => confirmArchive(plant)}
            onCancel={archive.dismiss}
          />
        )}
      </Show>
      <Show when={photosTarget()} keyed>
        {(plant) => (
          <PlantPhotosSheet
            plant={plant}
            photos={props.photos}
            onCancel={() => {
              setPhotosTarget(undefined);
            }}
          />
        )}
      </Show>
      <Show when={deleteOperation.target()} keyed>
        {(operation) => (
          <DeleteOperationConfirmation
            operation={operation}
            completed={deleteOperation.completed()}
            onConfirm={() => confirmDelete(operation)}
            onCancel={deleteOperation.dismiss}
          />
        )}
      </Show>
      <Show when={deleteMix.target()} keyed>
        {(mix) => (
          <DeleteSubstrateMixConfirmation
            mix={mix}
            completed={deleteMix.completed()}
            onConfirm={() => confirmDeleteSubstrateMix(mix)}
            onCancel={deleteMix.dismiss}
          />
        )}
      </Show>
    </main>
  );
};
