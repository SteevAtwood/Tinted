const SYMBOLS: Record<string, string> = {
  commandorcontrol: '⌘',
  cmdorctrl: '⌘',
  command: '⌘',
  cmd: '⌘',
  control: '⌃',
  ctrl: '⌃',
  alt: '⌥',
  option: '⌥',
  shift: '⇧',
  super: '⌘',
  meta: '⌘',
};

/** The hint on the pill. On macOS, {@code CommandOrControl+Shift+E} reads {@code ⌘⇧E}. */
export function hotkeyLabel(accelerator: string, platform: string): string {
  const parts = accelerator.split('+');
  if (platform !== 'darwin') {
    return parts.map((p) => (p.toLowerCase() === 'commandorcontrol' ? 'Ctrl' : p)).join('+');
  }
  return parts.map((part) => SYMBOLS[part.toLowerCase()] ?? part.toUpperCase()).join('');
}
