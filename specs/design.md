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

Dormancy does not interrupt care recording. After dormancy ends, watering attention excludes both the waterings and the time within dormant periods.

## Use cases and workflows

```mermaid
flowchart LR
  Browser -->|create with initial mix| Journal["Plant journal"]
  Browser -->|read and log operations| Journal
  Journal -->|persist| Storage["Journal and catalogs"]
  Journal -->|watering history| Monitor["Watering attention"]
  Monitor -->|pushes projection over WebSocket| Browser
  Journal -->|current plant details| Browser
  Journal -->|dormancy history| Browser
  Browser -->|join by identity| Garden["Garden / cemetery"]
```

- Operation-history mutations are serialized, and so are plant and dormancy edits. A repot that changes the plant's substrate commits both changes together. An operation commits only while its plant is active, and archiving changes only the plant's status.

- The garden shows care history during dormancy but suppresses watering attention, even if the latest projection still contains the plant.

- A failed refresh keeps the last complete projection. A recently archived plant may still appear in that projection, but the garden does not show it.
