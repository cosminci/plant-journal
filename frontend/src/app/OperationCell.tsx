import { For, Match, Show, Switch, untrack } from "solid-js";
import type { Component } from "solid-js";
import type * as Journal from "../domain/Journal";
import * as Labels from "./JournalLabels";
import { buildEditOperationControlId } from "./ControlIds";
import { MoistureGauge } from "./MoistureGauge";
import { ActionGlyph, ActionIcons } from "./ActionIcons";
import { InfoControl } from "./InfoControl";

interface OperationCellProps {
  readonly operation: Journal.Operation;
  readonly position: number;
  readonly section: "recent" | "historical";
  readonly substrateComponents: readonly Journal.SubstrateComponent[];
  readonly pesticides: readonly Journal.Pesticide[];
  readonly onEdit: () => void;
  // The history card and table render the same operation as twins; only the
  // viewport-visible twin may carry the focus-restore id so getElementById
  // resolves to a visible button. Defaults to true (this cell is the sole view).
  readonly ownsEditControlId?: boolean;
}

export const OperationCell: Component<OperationCellProps> = (props) => {
  const formatRecentDate = () => Labels.formatRecentDate(props.operation.date);
  const formatShortDate = () => Labels.formatShortDate(props.operation.date);
  const maybeCareDetails = untrack(() =>
    props.operation.details.kind === "care" ? props.operation.details : undefined,
  );
  const maybeMoisture = maybeCareDetails?.moisture;
  const maybeActions = maybeCareDetails?.actions;
  const resolveEditControlId = () =>
    (props.ownsEditControlId ?? true) ? buildEditOperationControlId(props.operation.id) : undefined;
  const formatPesticideNames = () =>
    maybeCareDetails && maybeCareDetails.pesticides.size > 0
      ? [...maybeCareDetails.pesticides]
          .map((id) => Labels.resolvePesticideLabel(id, props.pesticides))
          .join(", ")
      : null;

  return (
    <li
      class={`operation operation--${props.operation.details.kind}`}
      style={{ "view-transition-name": `journal-operation-${props.operation.id}` }}
    >
      <div class="operation__header">
        <time dateTime={props.operation.date}>
          <span class="operation__date-long">{formatRecentDate()}</span>
          <span class="operation__date-short">{formatShortDate()}</span>
        </time>
        <button
          id={resolveEditControlId()}
          class="inline-icon-action inline-icon-action--edit"
          type="button"
          aria-label={Labels.formatOperationEditLabel(
            props.operation,
            props.position,
            props.section,
          )}
          onClick={() => {
            props.onEdit();
          }}
        />
        <span class="operation__kind">{Labels.formatOperationKind(props.operation.details)}</span>
      </div>
      <dl class="operation__details">
        <For
          each={Labels.buildOperationDetailRows(
            props.operation.details,
            props.substrateComponents,
            props.pesticides,
          )}
        >
          {(detail) => (
            <Switch
              fallback={
                <>
                  <dt>{detail.label}</dt>
                  <dd>{detail.value}</dd>
                </>
              }
            >
              <Match when={detail.kind === "moisture" && maybeMoisture}>
                {(level) => (
                  <>
                    <dt class="operation__detail-label--compact">{detail.label}</dt>
                    <dd class="operation__detail-value--compact">
                      <MoistureGauge level={level()} />
                      <span class="operation__detail-value--compact-text">{detail.value}</span>
                    </dd>
                  </>
                )}
              </Match>
              <Match when={detail.kind === "actions" && maybeActions}>
                {(actionSet) => (
                  <>
                    <dt class="operation__detail-label--compact">{detail.label}</dt>
                    <dd class="operation__detail-value--compact">
                      <span class="action-icons">
                        <ActionIcons
                          actions={
                            new Set([...actionSet()].filter((action) => action !== "pesticide"))
                          }
                        />
                        <Show when={actionSet().has("pesticide")}>
                          <InfoControl
                            id={`pesticides-info-${props.operation.id}`}
                            label="Pesticides applied"
                            notes={formatPesticideNames()}
                            trigger={
                              <svg
                                class="action-icon action-icon--pesticide"
                                viewBox="0 0 24 24"
                                aria-hidden="true"
                              >
                                <ActionGlyph type="pesticide" />
                              </svg>
                            }
                          />
                        </Show>
                      </span>
                      <span class="operation__detail-value--compact-text">{detail.value}</span>
                    </dd>
                  </>
                )}
              </Match>
              <Match when={detail.kind === "pesticides"}>
                <dt class="operation__detail-label--compact">{detail.label}</dt>
                <dd class="operation__detail-value--compact">
                  <span class="operation__detail-value--compact-text">{detail.value}</span>
                </dd>
              </Match>
            </Switch>
          )}
        </For>
        <Show when={props.operation.details.maybeNote}>
          {(note) => <dd class="operation__note-value">{note()}</dd>}
        </Show>
      </dl>
    </li>
  );
};
