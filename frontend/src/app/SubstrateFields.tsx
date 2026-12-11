import { For, Index, Show } from "solid-js";
import type { Component } from "solid-js";
import type { SubstrateComponent, SubstrateComponentId } from "../domain/Journal";
import { InfoControl } from "./InfoControl";
import { resolveSubstrateComponentLabel } from "./JournalLabels";
import * as Controls from "./ControlIds";

export interface SubstratePartInput {
  readonly component: SubstrateComponentId;
  readonly share: number;
}

export const validateSubstrate = (parts: readonly SubstratePartInput[]) => {
  if (parts.length === 0) return "Add at least one substrate component.";
  if (parts.some((part) => !Number.isInteger(part.share) || part.share < 1 || part.share > 100))
    return "Each substrate share must be a whole number from 1 to 100%.";
  if (new Set(parts.map((part) => part.component)).size !== parts.length)
    return "Each substrate component can only be used once.";
  if (parts.reduce((total, part) => total + part.share, 0) > 100)
    return "Substrate shares cannot total more than 100%.";
  return undefined;
};

export const initialSubstrateParts = (
  components: readonly SubstrateComponent[],
): SubstratePartInput[] => {
  const firstActiveComponent = components.find(({ status }) => status === "active");
  return firstActiveComponent === undefined
    ? []
    : [{ component: firstActiveComponent.id, share: 100 }];
};

export const validateSubstrateSelection = (
  parts: readonly SubstratePartInput[],
  components: readonly SubstrateComponent[],
) => {
  const invalidShape = validateSubstrate(parts);
  if (invalidShape !== undefined) return invalidShape;
  const statuses = new Map(components.map(({ id, status }) => [id, status]));
  const selected = parts.map((part) => statuses.get(part.component));
  if (selected.includes(undefined)) return "Choose known substrate components.";
  if (selected.includes("archived")) return "Choose active substrate components.";
  return undefined;
};

interface SubstrateFieldsProps {
  readonly parts: readonly SubstratePartInput[];
  readonly components: readonly SubstrateComponent[];
  readonly onChange: (parts: SubstratePartInput[]) => void;
  readonly onAddComponent: () => void;
  readonly onEditComponent: (component: SubstrateComponent, returnFocusId: string) => void;
  readonly onSaveMix: () => void;
  readonly onLoadMix: () => void;
}

export const SubstrateFields: Component<SubstrateFieldsProps> = (props) => {
  const mixError = () => validateSubstrate(props.parts);
  const lastPart = () => props.parts.length === 1;
  const cannotExtend = () => availableComponent() === undefined;

  const updatePart = (index: number, update: Partial<SubstratePartInput>) => {
    props.onChange(
      props.parts.map((part, partIndex) => (partIndex === index ? { ...part, ...update } : part)),
    );
  };

  const availableComponent = () =>
    props.components
      .filter((component) => component.status === "active")
      .find((component) => !props.parts.some((part) => part.component === component.id));
  const selectedComponent = (id: SubstrateComponentId) =>
    props.components.find((component) => component.id === id);

  return (
    <fieldset class="field-group">
      <legend>Substrate mix</legend>
      <Index each={props.parts}>
        {(part, index) => (
          <div class="substrate-row">
            <div class="substrate-component">
              <select
                aria-label={`Component ${String(index + 1)}`}
                value={part().component}
                onChange={(event) => {
                  updatePart(index, {
                    component: event.currentTarget.value as SubstrateComponentId,
                  });
                }}
              >
                <For
                  each={props.components.filter(
                    (component) =>
                      component.id === part().component ||
                      (component.status === "active" &&
                        !props.parts.some((other) => other.component === component.id)),
                  )}
                >
                  {(component) => (
                    <option value={component.id}>
                      {resolveSubstrateComponentLabel(component.id, props.components)}
                    </option>
                  )}
                </For>
              </select>
              <Show when={selectedComponent(part().component)}>
                {(component) => {
                  const editControlId = Controls.buildEditSubstrateComponentControlId(
                    index,
                    component().id,
                  );
                  return (
                    <>
                      <InfoControl
                        id={`substrate-info-${String(index)}-${component().id}`}
                        label={`Information about ${component().data.name}`}
                        notes={component().data.maybeInfo}
                      />
                      <button
                        id={editControlId}
                        class="inline-icon-action inline-icon-action--edit"
                        type="button"
                        aria-label={`Edit ${component().data.name}`}
                        onClick={() => {
                          props.onEditComponent(component(), editControlId);
                        }}
                      />
                    </>
                  );
                }}
              </Show>
            </div>
            <div class="percentage-input">
              <input
                aria-label={`Component ${String(index + 1)} share`}
                type="number"
                min="1"
                max="100"
                required
                value={part().share}
                onInput={(event) => {
                  updatePart(index, { share: event.currentTarget.valueAsNumber });
                }}
              />
              <span aria-hidden="true">%</span>
            </div>
            <button
              class="icon-action"
              type="button"
              aria-label={`Remove component ${String(index + 1)}`}
              title={`Remove ${resolveSubstrateComponentLabel(part().component, props.components)}`}
              disabled={lastPart()}
              aria-describedby={lastPart() ? "substrate-keep-one-part" : undefined}
              onClick={() => {
                props.onChange(props.parts.filter((_, partIndex) => partIndex !== index));
              }}
            >
              <span aria-hidden="true">×</span>
            </button>
          </div>
        )}
      </Index>
      <div class="field-group__actions catalog-actions">
        <button
          class="compact-action"
          type="button"
          aria-label="Extend mix"
          disabled={cannotExtend()}
          aria-describedby={cannotExtend() ? "substrate-no-unused-component" : undefined}
          onClick={() => {
            const component = availableComponent();
            // The button is `disabled` when availableComponent() === undefined, so this guard's
            // false side is unreachable at runtime (domain invariant, not a testable DOM path).
            /* v8 ignore next */
            if (component !== undefined)
              props.onChange([...props.parts, { component: component.id, share: 1 }]);
          }}
        >
          Extend mix
        </button>
        <button
          id={Controls.saveSubstrateMixControlId}
          class="inline-icon-action inline-icon-action--save-mix"
          type="button"
          aria-label="Save mix"
          aria-describedby={mixError() !== undefined ? "substrate-mix-error" : undefined}
          disabled={mixError() !== undefined}
          onClick={() => {
            props.onSaveMix();
          }}
        >
          <svg
            viewBox="0 0 24 24"
            fill="none"
            stroke="currentColor"
            stroke-width="2"
            stroke-linecap="round"
            stroke-linejoin="round"
            aria-hidden="true"
          >
            <path d="M19 21H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h11l5 5v11a2 2 0 0 1-2 2z" />
            <polyline points="17 21 17 13 7 13 7 21" />
            <polyline points="7 3 7 8 15 8" />
          </svg>
        </button>
        <button
          id={Controls.loadSubstrateMixControlId}
          class="inline-icon-action inline-icon-action--load-mix"
          type="button"
          aria-label="Load saved mix"
          onClick={() => {
            props.onLoadMix();
          }}
        >
          <svg
            viewBox="0 0 24 24"
            fill="none"
            stroke="currentColor"
            stroke-width="2"
            stroke-linecap="round"
            stroke-linejoin="round"
            aria-hidden="true"
          >
            <path d="M22 19a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h5l2 3h9a2 2 0 0 1 2 2z" />
          </svg>
        </button>
        <button
          id={Controls.addSubstrateComponentControlId}
          class="compact-action catalog-action--define"
          type="button"
          onClick={() => {
            props.onAddComponent();
          }}
        >
          Define new component
        </button>
      </div>
      <span id="substrate-keep-one-part" hidden>
        A mix needs at least one component.
      </span>
      <span id="substrate-no-unused-component" hidden>
        No unused active components are available.
      </span>
      <Show when={mixError()}>
        {(message) => (
          <p id="substrate-mix-error" class="substrate-mix-hint">
            {message()}
          </p>
        )}
      </Show>
    </fieldset>
  );
};
