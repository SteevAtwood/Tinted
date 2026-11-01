// The one place main writes logs. Takes fixed event codes and metadata fields, so a caller has no
// way to pass an error object or a message that could hold clipboard text or the core token.

export type LogField = string | number | boolean;

export function logEvent(code: string, fields: Record<string, LogField> = {}): void {
  // eslint-disable-next-line no-console
  console.error(JSON.stringify({ code, ...fields }));
}

/** The class of an error, which is safe to log. Its message may have seen request data. */
export function errorName(error: unknown): string {
  return error instanceof Error ? error.name : 'unknown';
}
