# plant-journal design

## Overview

The journal owns plant identity and dated care history. Watering attention is a periodically refreshed projection, joined to current plant details only for presentation.

## Domain model

```mermaid
flowchart LR
  Plant -->|has history| Operation
  Operation --> Care & Repot
  Plant -->|current mix| Substrate
  Repot -->|replaces mix| Substrate
  Substrate -->|references| Component["Substrate component"]
  Substrate -->|saved as| Mix["Substrate mix"]
  Mix -->|loaded into| Substrate
  Care -->|may reference| Pesticide
  Plant -->|has dated| Photo
  Waterings["Watering history"] --> Attention["Watering attention"]
  Care --> Waterings
  Attention -->|by plant identity| Plant
```

- Creation establishes the plant's initial mix independently of operation history; the latest repot by recorded date and identifier replaces it as the current mix, not the order of entry. Catalog identities remain stable across edits so historical references keep their meaning.
- Editing or deleting a saved mix does not change a substrate already loaded from it.

- Archiving keeps plant history and its care-date range but prevents new operations; existing operation details may still be corrected without changing their date or kind.

- A logged operation may be permanently deleted from a plant's history, except a plant's current latest repot, which must remain so the plant's current substrate stays meaningful.

- Archiving a substrate component or pesticide prevents edits and new use. Existing references still resolve.

- Photos can be added or removed independently of care history. A photo and its thumbnail are immutable after upload.

## Dormancy

```mermaid
stateDiagram-v2
  [*] --> NotDormant: Register plant
  NotDormant --> Dormant: Start a period
  Dormant --> NotDormant: End the period
```

Archived plants retain dormancy history but cannot change it. Corrections can move period dates without opening or closing a period. Periods use UTC dates and cannot overlap or precede registration.

Dormant plants receive no watering assessment. After dormancy ends, the assessment excludes watering during the dormant period.

## Use cases and workflows

```mermaid
flowchart LR
  Browser -->|create with initial mix| Journal["Plant journal"]
  Browser -->|read and log operations| Journal
  Journal -->|persist| Storage["Journal and catalogs"]
  Journal -->|watering history| Monitor["Watering attention"]
  Monitor -->|pushes projection over WebSocket| Browser
  Journal -->|current plant details| Browser
  Browser -->|join by identity| Garden["Garden / cemetery"]
```

- Operation mutations are serialized. A latest-repot change that fails to update the plant compensates the operation write and preserves both failures if compensation also fails.

- The garden loads active plants and an archived count; the cemetery loads archived histories only when opened. After creation, the garden joins the new plant to the last complete attention projection and shows unavailable cadence until it has enough watering history. Unrelated attention identity mismatches fail the garden load; a recently archived plant may still appear in the last measurement.

- Later refresh failures keep the last complete projection.
