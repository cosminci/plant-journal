import { For, Match, Show, Switch, createMemo } from "solid-js";
import type { Component, JSX } from "solid-js";
import type * as Journal from "../domain/Journal";
import { InfoControl } from "./InfoControl";
import { formatLocalDate, formatSubstrate, resolvePlantDisplayName } from "./JournalLabels";
import * as Controls from "./ControlIds";
import { OperationCell } from "./OperationCell";
import { OperationHistory, type OperationHistoryChange } from "./OperationHistory";
import { SleepIcon } from "./SleepIcon";
import { useCardsView } from "./useCardsView";
import "./plant-card.css";
import "./plant-history.css";

interface PlantCardBaseProps {
  readonly operationPage: Journal.OperationPage;
  readonly substrateComponents: readonly Journal.SubstrateComponent[];
  readonly pesticides: readonly Journal.Pesticide[];
  readonly getOperations: (window: Journal.OperationWindow) => Promise<Journal.GetOperationsResult>;
  readonly operationChange: OperationHistoryChange | undefined;
  readonly onEdit: (operation: Journal.Operation) => void;
  readonly onViewPhotos: (plant: Journal.Plant) => void;
}

type PlantCardProps = PlantCardBaseProps &
  (
    | {
        readonly kind?: "garden";
        readonly plant: Journal.Plant;
        readonly watering?: Journal.WateringAttention | undefined;
        readonly measuredAt?: Journal.Instant | undefined;
        readonly dormantSince?: Journal.CalendarDate | undefined;
        readonly onLog: () => void;
        readonly onEditPlant: (plant: Journal.Plant) => void;
      }
    | {
        readonly kind: "cemetery";
        readonly plant: Journal.Plant;
        readonly dates: Journal.OperationDates;
      }
  );

interface WateringPresentation {
  readonly label: string;
  readonly delta: string;
  readonly details: JSX.Element;
}

const hour = 60n * 60n * 1000n;
const minute = 60_000;

const formatDuration = (duration: bigint) => {
  const roundedHours = (duration + hour - 1n) / hour;
  const days = roundedHours / 24n;
  const hours = roundedHours % 24n;
  return days > 0n
    ? `${String(days)}d${hours > 0n ? `${String(hours)}h` : ""}`
    : `${String(hours)}h`;
};

const formatAverageInterval = (duration: bigint) => {
  const roundedHours = (duration + hour - 1n) / hour;
  const days = roundedHours / 24n;
  const hours = roundedHours % 24n;
  const dayDescription = days === 1n ? "1 day" : `${String(days)} days`;
  const hourDescription = hours === 1n ? "1 hour" : `${String(hours)} hours`;
  return days === 0n
    ? hourDescription
    : hours === 0n
      ? dayDescription
      : `${dayDescription} and ${hourDescription}`;
};

const formatEvaluationAge = (measuredAt: Journal.Instant) => {
  const minutesAgo = Math.max(
    0,
    Math.floor((Date.now() - new Date(measuredAt).getTime()) / minute),
  );
  return `${String(minutesAgo)} ${minutesAgo === 1 ? "minute" : "minutes"} ago`;
};

const buildWateringPresentation = (
  watering: Journal.WateringAttention,
  measuredAt: Journal.Instant,
): WateringPresentation => {
  const evaluationAge = formatEvaluationAge(measuredAt);
  const renderDetails = (averageInterval: string) => (
    <dl class="watering-attention__details">
      <div>
        <dt>Watering operations</dt>
        <dd>{String(watering.sampleCount)} considered</dd>
      </div>
      <div>
        <dt>Average interval</dt>
        <dd>{averageInterval}</dd>
      </div>
      <div>
        <dt>Evaluated</dt>
        <dd>{evaluationAge}</dd>
      </div>
    </dl>
  );

  switch (watering.kind) {
    case "unavailable":
      return {
        label: "Watering cadence unavailable",
        delta: "",
        details: (
          <p class="watering-attention__unavailable-details">Insufficient watering operations.</p>
        ),
      };
    case "current":
      return {
        label: "Watering current",
        delta: `in ${formatDuration(watering.averageInterval - watering.elapsed)}`,
        details: renderDetails(formatAverageInterval(watering.averageInterval)),
      };
    case "overdue":
      return {
        label: "Watering overdue",
        delta: `late ${formatDuration(watering.elapsed - watering.averageInterval)}`,
        details: renderDetails(formatAverageInterval(watering.averageInterval)),
      };
    case "redAlert":
      return {
        label: "Watering red alert",
        delta: `late ${formatDuration(watering.elapsed - watering.averageInterval)}`,
        details: renderDetails(formatAverageInterval(watering.averageInterval)),
      };
  }
};

const WateringStatus: Component<{
  watering: Journal.WateringAttention;
  measuredAt: Journal.Instant;
  plantName: string;
  plant: Journal.PlantId;
}> = (props) => {
  const presentation = createMemo(() =>
    buildWateringPresentation(props.watering, props.measuredAt),
  );
  const detailsId = () => `watering-attention-${props.plant}`;

  return (
    <aside class={`watering-attention watering-attention--${props.watering.kind}`}>
      <span class="watering-attention__icon" role="img" aria-label={presentation().label} />
      <span class="watering-attention__delta">{presentation().delta}</span>
      <InfoControl
        id={detailsId()}
        label={`Watering attention details for ${props.plantName}`}
        notes={presentation().details}
      />
    </aside>
  );
};

export const PlantCard: Component<PlantCardProps> = (props) => {
  const name = () => resolvePlantDisplayName(props.plant);
  const cardsView = useCardsView();
  // Operations arrive newest-first. The stacked cards view reads top-to-bottom,
  // so it keeps that order (newest on top); the desktop row reads left-to-right
  // oldest→newest, so only it reverses.
  const recentOperations = createMemo(() =>
    cardsView()
      ? [...props.operationPage.operations]
      : [...props.operationPage.operations].reverse(),
  );

  return (
    <article
      class="plant-card"
      classList={{ "plant-card--archived": props.kind === "cemetery" }}
      aria-label={name()}
    >
      <div class="plant-card__row">
        <Switch
          fallback={
            <aside class="attention-pending" aria-label={`Attention pending for ${name()}`}>
              <span class="attention-pending__icon" aria-hidden="true" />
            </aside>
          }
        >
          <Match when={props.kind === "cemetery" && props}>
            {(entry) => (
              <aside class="recorded-life" aria-label={`Recorded care dates for ${name()}`}>
                <span class="recorded-life__stone" aria-hidden="true">
                  RIP
                </span>
                <span class="recorded-life__dates">
                  <Show
                    when={(() => {
                      const dates = entry().dates;
                      return dates.kind === "recorded" && dates;
                    })()}
                    fallback="Unknown"
                  >
                    {(dates) => (
                      <>
                        <time dateTime={dates().first}>{formatLocalDate(dates().first)}</time>
                        <span aria-hidden="true">–</span>
                        <time dateTime={dates().last}>{formatLocalDate(dates().last)}</time>
                      </>
                    )}
                  </Show>
                </span>
              </aside>
            )}
          </Match>
          <Match when={props.kind !== "cemetery" && props.dormantSince}>
            {(since) => (
              <aside class="watering-attention watering-attention--dormant" aria-label="Dormant">
                <span class="watering-attention__icon" role="img" aria-label="Dormancy icon">
                  <SleepIcon class="dormancy-status__icon" />
                </span>
                <span class="watering-attention__delta">
                  {Math.max(0, Math.floor((Date.now() - Date.parse(since())) / 86_400_000))} days
                </span>
              </aside>
            )}
          </Match>
          <Match
            when={
              props.kind !== "cemetery" &&
              props.watering !== undefined &&
              props.measuredAt !== undefined && {
                watering: props.watering,
                measuredAt: props.measuredAt,
              }
            }
          >
            {(attention) => (
              <WateringStatus
                watering={attention().watering}
                measuredAt={attention().measuredAt}
                plantName={name()}
                plant={props.plant.id}
              />
            )}
          </Match>
        </Switch>
        <div class="plant-summary">
          <header class="plant-card__header">
            <div>
              <p class="eyebrow">{props.plant.details.location}</p>
              <h2>{name()}</h2>
              <p class="plant-card__species">{props.plant.details.species}</p>
            </div>
            <div class="plant-card__actions">
              <button
                id={Controls.buildPlantPhotosControlId(props.plant.id)}
                class="inline-icon-action inline-icon-action--photos"
                type="button"
                aria-label={`Photos for ${name()}`}
                title={`Photos for ${name()}`}
                onClick={() => {
                  props.onViewPhotos(props.plant);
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
                  <rect x="3" y="3" width="18" height="18" rx="2" />
                  <circle cx="8.5" cy="8.5" r="1.5" />
                  <polyline points="21 15 16 10 5 21" />
                </svg>
              </button>
              <Show when={props.kind !== "cemetery" && props}>
                {(entry) => (
                  <button
                    id={Controls.buildEditPlantControlId(props.plant.id)}
                    class="inline-icon-action inline-icon-action--edit"
                    type="button"
                    aria-label={`Edit ${name()}`}
                    title={`Edit ${name()}`}
                    onClick={() => {
                      entry().onEditPlant(props.plant);
                    }}
                  />
                )}
              </Show>
            </div>
          </header>
          <dl class="plant-facts">
            <dt>Substrate</dt>
            <dd>{formatSubstrate(props.plant.details.substrate, props.substrateComponents)}</dd>
          </dl>
        </div>
        <Show
          when={recentOperations().length > 0}
          fallback={
            <p class="empty-history">
              <span>No operations yet.</span>
            </p>
          }
        >
          <ol class="operation-list" aria-label="Recent operations" role="list">
            <For each={recentOperations()}>
              {(operation, index) => (
                <OperationCell
                  operation={operation}
                  position={index() + 1}
                  section="recent"
                  substrateComponents={props.substrateComponents}
                  pesticides={props.pesticides}
                  onEdit={() => {
                    props.onEdit(operation);
                  }}
                />
              )}
            </For>
          </ol>
        </Show>
        <Show when={props.kind !== "cemetery" && props}>
          {(entry) => (
            <button
              id={Controls.buildLogOperationControlId(props.plant.id)}
              class="add-operation"
              type="button"
              aria-label={`Log operation for ${name()}`}
              title={`Log operation for ${name()}`}
              onClick={() => {
                entry().onLog();
              }}
            >
              <span aria-hidden="true">+</span>
            </button>
          )}
        </Show>
      </div>
      <Show when={props.operationPage.hasNextPage}>
        <OperationHistory
          plant={props.plant.id}
          substrateComponents={props.substrateComponents}
          pesticides={props.pesticides}
          getOperations={props.getOperations}
          operationChange={props.operationChange}
          onEdit={props.onEdit}
        />
      </Show>
    </article>
  );
};
