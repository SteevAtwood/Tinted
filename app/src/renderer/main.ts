// Renderer entry. It only renders snapshots from main and reports user intents. It never sees
// clipboard text, and everything it shows goes through textContent.
import './styles/tokens.css';
import './styles/pill.css';
import { t } from '../shared/i18n';
import type { Snapshot } from '../shared/ipc';
import {
  announcement,
  footerToday,
  panelSubheader,
  pillView,
  rowView,
  toastView,
  type RowView,
} from './view';

const DRAG_THRESHOLD_PX = 3;
const CLOCK_REFRESH_MS = 30_000;
const TOAST_MS = 6000;
const SVG_NS = 'http://www.w3.org/2000/svg';

function element<T extends Element>(selector: string, root: ParentNode = document): T {
  const found = root.querySelector<T>(selector);
  if (!found) {
    throw new Error(`missing element ${selector}`);
  }
  return found;
}

const api = window.tinted;
const pill = element<HTMLElement>('.pill');
const panel = element<HTMLElement>('.panel');
const feed = element<HTMLElement>('.feed');
const announcer = element<HTMLElement>('.announcer');
const toast = element<HTMLElement>('.toast');

let latest: Snapshot | null = null;
let lastPulseSeq = 0;
let lastAnnounced = '';
let shownToastSeq = 0;
let toastDismissedSeq = 0;
let toastTimer: ReturnType<typeof setTimeout> | null = null;

function setShield(root: HTMLElement, state: string): void {
  element<SVGUseElement>('.shield use', root).setAttribute(
    'href',
    state === 'error' ? '#shield-alert' : '#shield',
  );
}

function setText(selector: string, root: ParentNode, text: string): void {
  element(selector, root).textContent = text;
}

function shieldIcon(): SVGElement {
  const svg = document.createElementNS(SVG_NS, 'svg');
  svg.setAttribute('class', 'shield');
  svg.setAttribute('aria-hidden', 'true');
  const use = document.createElementNS(SVG_NS, 'use');
  use.setAttribute('href', '#shield');
  svg.append(use);
  return svg;
}

function actionButton(label: string, onClick: () => void): HTMLButtonElement {
  const button = document.createElement('button');
  button.type = 'button';
  button.textContent = label;
  button.addEventListener('click', onClick);
  return button;
}

/** Allowing is for good, so it takes two clicks: the first turns the button into a question. */
function allowButton(rowId: string): HTMLButtonElement {
  const button = actionButton(t('action.allow'), () => {
    if (button.dataset['confirm'] === '1') {
      api.allow(rowId);
    } else {
      button.dataset['confirm'] = '1';
      button.textContent = t('action.allowConfirm');
    }
  });
  return button;
}

function rowActions(view: RowView): HTMLElement {
  const actions = document.createElement('div');
  actions.className = 'row-actions';
  if (view.canClean) {
    actions.append(
      actionButton(t('action.clean'), () => api.clean()),
      actionButton(t('action.keep'), () => api.keep()),
    );
  }
  if (view.canUndo) {
    actions.append(actionButton(t('action.undo'), () => api.undo()));
  }
  if (view.canAllow) {
    actions.append(allowButton(view.id));
  }
  return actions;
}

function renderToast(snapshot: Snapshot): void {
  const view = toastView(snapshot);
  const dismissed = !view || view.seq === toastDismissedSeq;
  toast.hidden = dismissed || snapshot.expanded;
  if (!view || dismissed) {
    return;
  }
  setText('.toast-text', toast, view.text);
  const action = element<HTMLButtonElement>('.toast-action', toast);
  action.textContent = view.actionLabel;
  action.dataset['action'] = view.action;
  if (view.seq !== shownToastSeq) {
    shownToastSeq = view.seq;
    armToastTimer();
  }
}

function armToastTimer(): void {
  if (toastTimer) {
    clearTimeout(toastTimer);
  }
  toastTimer = setTimeout(() => {
    toastDismissedSeq = shownToastSeq;
    toast.hidden = true;
  }, TOAST_MS);
}

function renderFeed(snapshot: Snapshot, now: number): void {
  const scroll = feed.scrollTop;
  if (snapshot.feed.length === 0) {
    const empty = document.createElement('div');
    empty.className = 'empty';
    const words = document.createElement('p');
    words.textContent = t('empty.feed');
    empty.append(shieldIcon(), words);
    feed.replaceChildren(empty);
    return;
  }
  feed.replaceChildren(
    ...snapshot.feed.map((row) => {
      const view = rowView(row, now);
      const item = document.createElement('article');
      item.className = 'row';
      item.dataset['action'] = view.action;
      const first = document.createElement('div');
      first.className = 'row-first';
      const title = document.createElement('b');
      title.textContent = view.title;
      const count = document.createElement('span');
      count.textContent = view.count;
      const chip = document.createElement('span');
      chip.className = 'chip';
      chip.textContent = view.source;
      const age = document.createElement('span');
      age.className = 'age';
      age.textContent = view.age;
      first.append(title, count, chip, age);
      const outcome = document.createElement('div');
      outcome.className = 'row-second';
      outcome.textContent = view.outcome;
      if (view.placeholder) {
        const placeholder = document.createElement('span');
        placeholder.className = 'placeholder';
        placeholder.textContent = view.placeholder;
        outcome.append(placeholder);
      }
      item.append(first, outcome);
      if (view.canClean || view.canUndo || view.canAllow) {
        item.append(rowActions(view));
      }
      return item;
    }),
  );
  feed.scrollTop = scroll;
}

function render(snapshot: Snapshot): void {
  const now = Date.now();
  const view = pillView(snapshot, now);

  pill.dataset['state'] = view.state;
  panel.dataset['state'] = view.state;
  pill.hidden = snapshot.expanded;
  panel.hidden = !snapshot.expanded;
  setShield(pill, view.state);
  setShield(panel, view.state);

  setText('.label', pill, view.label);
  const meta = element<HTMLElement>('.meta', pill);
  meta.textContent = view.meta;
  meta.hidden = view.meta === '';
  setText('.hint', pill, view.hint);
  element<HTMLElement>('.hint', pill).hidden = view.hint === '';
  const retry = element<HTMLButtonElement>('.retry', pill);
  retry.textContent = t('action.retry');
  retry.hidden = !view.showRetry;

  setText('.label', panel, view.label);
  const toggle = element<HTMLButtonElement>('.toggle', panel);
  toggle.textContent = view.toggleLabel;
  toggle.hidden = view.showRetry;
  const panelRetry = element<HTMLButtonElement>('.retry', panel);
  panelRetry.textContent = t('action.retry');
  panelRetry.hidden = !view.showRetry;
  const close = element<HTMLButtonElement>('.close', panel);
  close.textContent = '✕';
  close.setAttribute('aria-label', t('action.close'));
  setText('.subheader', panel, panelSubheader(snapshot));
  setText('.today', panel, footerToday(snapshot, now));
  setText('.open-audit', panel, t('footer.openAudit'));
  renderFeed(snapshot, now);
  renderToast(snapshot);

  if (snapshot.pulse && snapshot.pulse.seq !== lastPulseSeq) {
    lastPulseSeq = snapshot.pulse.seq;
    playPulse(snapshot.pulse.level);
  }
  const words = announcement(snapshot);
  if (words !== lastAnnounced) {
    lastAnnounced = words;
    announcer.textContent = words;
  }
}

function playPulse(level: string): void {
  pill.dataset['pulse'] = level;
  // Forcing a style pass restarts the animation when the same pulse plays twice in a row.
  pill.classList.remove('pulsing');
  void pill.offsetWidth;
  pill.classList.add('pulsing');
}

pill.addEventListener('animationend', (event) => {
  if (event.animationName === 'pill-pulse') {
    pill.classList.remove('pulsing');
  }
});

for (const surface of [pill, panel, toast]) {
  surface.addEventListener('pointerenter', () => api.setPointerInside(true));
  surface.addEventListener('pointerleave', () => api.setPointerInside(false));
}

// A press that moves is a drag along the top edge. One that stays put is a click, which expands.
let press: { lastX: number; startX: number; dragging: boolean } | null = null;

pill.addEventListener('pointerdown', (event) => {
  if ((event.target as Element).closest('button')) {
    return;
  }
  press = { lastX: event.screenX, startX: event.screenX, dragging: false };
  pill.setPointerCapture(event.pointerId);
});

pill.addEventListener('pointermove', (event) => {
  if (!press) {
    return;
  }
  if (!press.dragging && Math.abs(event.screenX - press.startX) < DRAG_THRESHOLD_PX) {
    return;
  }
  press.dragging = true;
  api.drag(event.screenX - press.lastX);
  press.lastX = event.screenX;
});

pill.addEventListener('pointerup', () => {
  if (!press) {
    return;
  }
  if (press.dragging) {
    api.dragEnd();
  } else {
    api.setExpanded(true);
  }
  press = null;
});

pill.addEventListener('pointercancel', () => {
  press = null;
});

// Hovering a toast keeps it, and leaving gives it the full time again.
toast.addEventListener('pointerenter', () => {
  if (toastTimer) {
    clearTimeout(toastTimer);
    toastTimer = null;
  }
});
toast.addEventListener('pointerleave', () => armToastTimer());
element('.toast-text', toast).addEventListener('click', () => api.setExpanded(true));
element<HTMLButtonElement>('.toast-action', toast).addEventListener('click', (event) => {
  if ((event.currentTarget as HTMLButtonElement).dataset['action'] === 'clean') {
    api.clean();
  } else {
    api.undo();
  }
});

element('.retry', pill).addEventListener('click', () => api.retry());
element('.retry', panel).addEventListener('click', () => api.retry());
element('.toggle', panel).addEventListener('click', () => api.toggleMode());
element('.close', panel).addEventListener('click', () => api.setExpanded(false));
element('.open-audit', panel).addEventListener('click', () => api.openAuditLog());

window.addEventListener('keydown', (event) => {
  if (event.key === 'Escape') {
    api.setExpanded(false);
  }
});

api.onSnapshot((snapshot) => {
  latest = snapshot;
  render(snapshot);
});

// The paused time and the age of each row read the clock, and only their words change.
setInterval(() => {
  if (latest) {
    render(latest);
  }
}, CLOCK_REFRESH_MS);
