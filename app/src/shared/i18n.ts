import en from '../renderer/i18n/en.json';

export type CopyKey = keyof typeof en;

/** One UI string, docs/DESIGN.md §10. A placeholder without a value stays visible, as a clue. */
export function t(key: CopyKey, values: Record<string, string | number> = {}): string {
  return en[key].replace(/\{(\w+)\}/g, (match, name: string) => {
    const value = values[name];
    return value === undefined ? match : String(value);
  });
}
