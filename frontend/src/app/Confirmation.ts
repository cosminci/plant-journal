import { createSignal } from "solid-js";
import type { Accessor } from "solid-js";

export interface Confirmation<T> {
  readonly target: Accessor<T | undefined>;
  readonly completed: Accessor<boolean>;
  readonly request: (target: T) => void;
  readonly complete: () => void;
  readonly dismiss: () => void;
}

export const createConfirmation = <T>(): Confirmation<T> => {
  const [target, setTarget] = createSignal<T>();
  const [completed, setCompleted] = createSignal(false);
  return {
    target,
    completed,
    request: (value) => {
      setCompleted(false);
      setTarget(() => value);
    },
    complete: () => {
      setCompleted(true);
      setTarget(undefined);
    },
    dismiss: () => {
      setTarget(undefined);
    },
  };
};

export const buildArchiveConfirmationAction = <Id, Entry extends { readonly id: Id }>(
  maybeEntry: Entry | undefined,
  controlId: (id: Id) => string,
  confirmation: Confirmation<Entry>,
) =>
  maybeEntry === undefined
    ? undefined
    : {
        controlId: controlId(maybeEntry.id),
        onClick: () => {
          confirmation.request(maybeEntry);
        },
      };
