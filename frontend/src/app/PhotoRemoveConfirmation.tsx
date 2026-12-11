import type { Component } from "solid-js";
import type * as Journal from "../domain/Journal";
import { ConfirmationDialog } from "./ConfirmationDialog";
import { photosSheetCloseControlId, buildRemovePhotoControlId } from "./ControlIds";
import { formatLocalDateTime } from "./JournalLabels";

interface PhotoRemoveConfirmationProps {
  readonly photo: Journal.PlantPhoto;
  readonly completed: boolean;
  readonly onConfirm: () => Promise<string | undefined>;
  readonly onCancel: () => void;
}

export const PhotoRemoveConfirmation: Component<PhotoRemoveConfirmationProps> = (props) => (
  <ConfirmationDialog
    ariaLabel={`Remove photo from ${formatLocalDateTime(props.photo.capturedAt)}`}
    consequenceId="remove-photo-consequence"
    title={<>Remove photo?</>}
    consequence={<>This permanently removes the photo. Removal cannot be undone.</>}
    confirmLabel="Remove permanently"
    completed={props.completed}
    returnFocus={{
      kind: "restoreOrFallback",
      expectedId: buildRemovePhotoControlId(props.photo.id),
      fallbackId: photosSheetCloseControlId,
    }}
    onConfirm={props.onConfirm}
    onCancel={props.onCancel}
  />
);
