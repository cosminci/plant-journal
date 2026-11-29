# Plant dormancy

**Classification:** feature

## What and why

Pause watering attention during dormancy without interrupting the care journal.

## Domain

```mermaid
stateDiagram-v2
    state "Not dormant: assess watering" as NotDormant
    state "Dormant: show elapsed days" as Dormant
    [*] --> NotDormant: Register plant
    NotDormant --> Dormant: Start dormancy
    Dormant --> NotDormant: End dormancy
```

Plants start not dormant at registration. A period with no end date means the plant is currently dormant.

## Design evolution

| API | Before | After |
| --- | --- | --- |
| Plant | No fixed registration time | Stores the registration instant separately from operation dates. |
| Plant manager | No dormancy API | Reads history and validates start, end, or date correction under the plant update lock. |
| Dormancy store | New | Reads periods, inserts a period, and saves validated date edits in one transaction. |
| Attention store | Reads recent waterings | Reads a bounded sample within requested time windows. The monitor requests non-dormant windows newest first. |

### Component diagram

```mermaid
flowchart TD
  Manager["PlantManager"] --> Plants["PlantStore"]
  Manager --> Dormancy["DormancyStore"]
  Monitor["PlantAttentionMonitor"] --> Dormancy
  Monitor --> Samples["PlantAttentionStore"]
  Plants -.-> SqlitePlants["SqlitePlantStore"]
  Dormancy -.-> SqliteDormancy["SqliteDormancyStore"]
  Samples -.-> SqlitePlants
  SqlitePlants --> DB[("SQLite")]
  SqliteDormancy --> DB
```

Dashed arrows connect ports to their SQLite implementations.

## Contracts

### HTTP and attention feed

| Endpoint | Change |
| --- | --- |
| `GET /plants` | Adds required `registeredAt` to each plant, including archived plants. |
| `GET /plants/{plantId}/dormancy` | Returns `{ periods }` in chronological order. Each period is `{ id, startedAt, endedAt }`. Dates are ISO calendar dates; `endedAt` is `null` for an open period. |
| `PATCH /plants/{plantId}/dormancy` | Accepts `{ kind: "start" \| "end" }` or `{ kind: "correctDates", periods: [{ id, startedAt, endedAt }] }`. The server sets transition dates from its UTC calendar. Returns the saved `{ periods }`. An invalid edit returns `422`. |
| `GET /attention` and `/attention/feed` | Keep `{ plantId, watering }` unchanged. Complete snapshots omit dormant plants. Each snapshot replaces the previous one, so omitted entries do not linger. |

The garden joins the plant catalog, dormancy history, and watering attention by plant ID. **Edit plant** sends dormancy changes via `PATCH`; the garden uses the returned history immediately and hides cached watering attention while the plant is dormant. Missing attention does not imply dormancy.

A successful dormancy save requests an attention refresh. If refresh fails, the save stands and the feed keeps the last complete projection.

### SQLite

The first release stored dormancy boundaries as timestamps in V3. The calendar-day amendment (#262, V4) changed storage to integer days and start/end transitions to the server's UTC calendar. It converts existing boundaries to UTC dates and preserves period IDs and open periods.

**Flyway: `V3__plant_dormancy.sql`**

```sql
alter table plant add column registered_at text;

create table dormancy_period (
    id text not null primary key,
    plant_id text not null references plant(id),
    started_at text not null,
    ended_at text
) strict;

create index dormancy_period_plant_started_idx on dormancy_period (plant_id, started_at);

alter table operation add column is_watering integer
    check (is_watering in (0, 1));

create index operation_watering_plant_date_id_idx
    on operation (plant_id, date desc, id desc) where is_watering = 1;
```

Scala determines whether an operation includes watering from its typed actions. The operation adapter stores that value with the payload on inserts and edits. Attention reads by the stored flag and supplied date bounds. The existing index still serves journal pagination.

Follow the [one-time dormancy migration](../../../../unraid/README.md#one-time-dormancy-migration) for journals created before V3. V4 does not require another backfill.

## Acceptance

- **Garden.** List dormant plants after all awake plants. Show the crescent moon with three Zs only during dormancy. The icon and the number of full dormant days replace all watering attention. The icon is not a button.

- **Edit plant.** Place the cemetery and dormancy icons in the **Save** row. The dormancy icon opens one sheet with **Start dormancy** or **End dormancy** and up to 10 editable periods without pagination. Show the open period first, then closed periods by descending end date. Show the start and end dates on one row with an arrow between them and no visible labels. Show **Ongoing** in place of an open period's end date. **Save** applies date edits together; **Cancel** discards them. Starting or ending dormancy requires separate confirmation, uses the server's UTC date, and keeps unsaved date edits visible in the sheet. Closing the sheet preserves the plant draft and restores focus to the dormancy icon. Dates must stay in order and cannot be in the future. Periods can touch but cannot overlap. Invalid edits save nothing and keep the draft visible with an error.

- **Initial date.** A new plant starts outside dormancy at creation. The operator seeds existing plants with their earliest recorded operation, or the seed time if there are no operations. No dormancy date can precede the UTC date of this fixed starting point.

- **Watering attention.** Care and repot operations can still be logged. Attention skips dormant plants. When dormancy ends, attention resumes using waterings and elapsed time outside dormant periods. Boundaries are midnight UTC; a watering at the start is excluded, and one at the end counts. A period that starts and ends on the same day excludes no time. Date corrections recalculate attention without changing the journal.

- **Archive.** Move **Move to cemetery** from the card to **Edit plant** using its existing icon. Keep the existing confirmation. Cancel returns focus to the archive action and preserves the draft. Confirming archives the plant without saving draft edits.

- **Cemetery.** Show `registeredAt` as the birth date instead of the first operation date. Keep the last operation date as the end date; if there are no operations, show only the birth date.

## Doc Sync

| Document / section | Required edit |
| --- | --- |
| [Design](../../../design.md#dormancy) | Records the dormancy lifecycle and its effect on watering attention. |
| [Contracts](../../../contracts.md#attention-feed) | Defines what absence from an attention projection means. |
| [Unraid runbook](../../../../unraid/README.md#one-time-dormancy-migration) | Owns the pre-V3 backfill procedure. |
