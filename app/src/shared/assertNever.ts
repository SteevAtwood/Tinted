/** The compiler proves this unreachable. Variants are metadata, so naming one is safe. */
export function assertNever(value: never): never {
  throw new Error(`unhandled variant: ${String(value)}`);
}
