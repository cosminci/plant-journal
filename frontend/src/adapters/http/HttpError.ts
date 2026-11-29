export const coerceToError = (error: unknown, fallbackMessage: string): Error =>
  error instanceof Error ? error : new Error(fallbackMessage, { cause: error });

export const buildHttpError = (status: number, body: unknown): Error => {
  const message =
    typeof body === "object" && body !== null && "message" in body ? body.message : body;
  return Object.assign(
    new Error(
      typeof message === "string" && message.trim() !== "" ? message : `HTTP ${String(status)}`,
    ),
    { status },
  );
};
