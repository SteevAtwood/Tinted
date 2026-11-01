import type { ErrorReason } from '../shared/ipc';
import type { DaemonInfo } from './daemonFile';
import type { AuditEvent } from './protectionState';
import type { Mode } from './settings';

const REQUEST_TIMEOUT_MS = 1000;
/** One event can list every finding of a large input, so this is far above a typical frame. */
const MAX_SSE_BUFFER_CHARS = 16 * 1024 * 1024;

/** Names the endpoint and the shape problem only. Bodies never reach an error. */
export class CoreRequestError extends Error {
  override readonly name = 'CoreRequestError';

  constructor(
    readonly endpoint: string,
    readonly reason: ErrorReason,
    problem: string,
  ) {
    super(`${endpoint}: ${problem}`);
  }
}

export interface Health {
  mode: Mode;
  version: string;
}

export interface Status {
  mode: Mode;
  policyId: string;
  ruleCount: number;
  maxInputBytes: number;
}

export interface CoreClient {
  health(): Promise<Health>;
  status(): Promise<Status>;
  ruleNames(): Promise<Record<string, string>>;
  setMode(mode: Mode): Promise<Status>;
  shutdown(): Promise<void>;
  /** Resolves when the stream ends. Rejects when it breaks. Abort the signal to stop it. */
  streamEvents(signal: AbortSignal, onEvent: (event: AuditEvent) => void): Promise<void>;
}

function record(value: unknown, endpoint: string): Record<string, unknown> {
  if (typeof value !== 'object' || value === null) {
    throw new CoreRequestError(endpoint, 'timeout', 'not an object');
  }
  return value as Record<string, unknown>;
}

function parseMode(value: unknown, endpoint: string): Mode {
  if (value !== 'ON' && value !== 'OFF') {
    throw new CoreRequestError(endpoint, 'timeout', 'unexpected mode');
  }
  return value;
}

function parseStatus(value: unknown, endpoint: string): Status {
  const v = record(value, endpoint);
  const { policyId, ruleCount, maxInputBytes } = v;
  if (
    typeof policyId !== 'string' ||
    typeof ruleCount !== 'number' ||
    typeof maxInputBytes !== 'number'
  ) {
    throw new CoreRequestError(endpoint, 'timeout', 'unexpected status shape');
  }
  return { mode: parseMode(v['mode'], endpoint), policyId, ruleCount, maxInputBytes };
}

/** Null for anything that is not a usable event, so a bad frame costs one row and not the stream. */
export function parseAuditEvent(value: unknown): AuditEvent | null {
  if (typeof value !== 'object' || value === null) {
    return null;
  }
  const v = value as Record<string, unknown>;
  const { id, timestamp, source, action, findings } = v;
  if (
    typeof id !== 'number' ||
    typeof timestamp !== 'string' ||
    typeof source !== 'string' ||
    (action !== 'ALLOW' && action !== 'WARN' && action !== 'REDACT' && action !== 'BLOCK') ||
    !Array.isArray(findings)
  ) {
    return null;
  }
  const parsed: AuditEvent['findings'] = [];
  for (const finding of findings as unknown[]) {
    if (typeof finding !== 'object' || finding === null) {
      return null;
    }
    const { ruleId, fingerprint } = finding as Record<string, unknown>;
    if (typeof ruleId !== 'string' || typeof fingerprint !== 'string') {
      return null;
    }
    parsed.push({ ruleId, fingerprint });
  }
  return { id, timestamp, source, action, findings: parsed };
}

/** Splits an event stream into the {@code data} of each event, however the bytes were chunked. */
export class SseParser {
  private buffer = '';

  push(chunk: string): string[] {
    this.buffer = (this.buffer + chunk).replace(/\r\n/g, '\n');
    if (this.buffer.length > MAX_SSE_BUFFER_CHARS) {
      throw new CoreRequestError('/v1/events', 'timeout', 'frame too large');
    }
    const events: string[] = [];
    for (let end = this.buffer.indexOf('\n\n'); end !== -1; end = this.buffer.indexOf('\n\n')) {
      const data = this.buffer
        .slice(0, end)
        .split('\n')
        .filter((line) => line.startsWith('data:'))
        .map((line) => line.slice('data:'.length).trimStart())
        .join('\n');
      this.buffer = this.buffer.slice(end + 2);
      if (data) {
        events.push(data);
      }
    }
    return events;
  }
}

function failure(endpoint: string, error: unknown): CoreRequestError {
  if (error instanceof CoreRequestError) {
    return error;
  }
  const name = error instanceof Error ? error.name : '';
  return name === 'TimeoutError' || name === 'AbortError'
    ? new CoreRequestError(endpoint, 'timeout', 'timed out')
    : new CoreRequestError(endpoint, 'offline', 'connection failed');
}

/** Loopback only, by construction. Main's fetch sends no Origin, which the daemon would refuse. */
export function createCoreClient(info: DaemonInfo): CoreClient {
  const base = `http://127.0.0.1:${info.port}`;
  const headers = { Authorization: `Bearer ${info.token}` };

  async function request(endpoint: string, init: RequestInit = {}): Promise<unknown> {
    try {
      const response = await fetch(base + endpoint, {
        ...init,
        headers: { ...headers, ...init.headers },
        signal: AbortSignal.timeout(REQUEST_TIMEOUT_MS),
      });
      if (!response.ok) {
        await response.body?.cancel();
        const reason = response.status === 503 ? 'timeout' : 'offline';
        throw new CoreRequestError(endpoint, reason, `status ${response.status}`);
      }
      return (await response.json()) as unknown;
    } catch (error) {
      throw failure(endpoint, error);
    }
  }

  return {
    async health() {
      const v = record(await request('/v1/health'), '/v1/health');
      if (v['status'] !== 'ok' || typeof v['version'] !== 'string') {
        throw new CoreRequestError('/v1/health', 'timeout', 'unexpected health shape');
      }
      return { mode: parseMode(v['mode'], '/v1/health'), version: v['version'] };
    },
    async status() {
      return parseStatus(await request('/v1/status'), '/v1/status');
    },
    async ruleNames() {
      const v = record(await request('/v1/rules'), '/v1/rules');
      const names: Record<string, string> = {};
      if (Array.isArray(v['rules'])) {
        for (const rule of v['rules'] as unknown[]) {
          const { id, name } = record(rule, '/v1/rules');
          if (typeof id === 'string' && typeof name === 'string') {
            names[id] = name;
          }
        }
      }
      return names;
    },
    async setMode(mode) {
      const value = await request('/v1/mode', {
        method: 'POST',
        body: JSON.stringify({ mode }),
      });
      return parseStatus(value, '/v1/mode');
    },
    async shutdown() {
      await request('/v1/shutdown', { method: 'POST' });
    },
    async streamEvents(signal, onEvent) {
      let response: Response;
      try {
        response = await fetch(`${base}/v1/events`, { headers, signal });
      } catch (error) {
        throw failure('/v1/events', error);
      }
      if (!response.ok || !response.body) {
        await response.body?.cancel();
        throw new CoreRequestError('/v1/events', 'offline', `status ${response.status}`);
      }
      const parser = new SseParser();
      const reader = response.body.pipeThrough(new TextDecoderStream()).getReader();
      try {
        for (;;) {
          const { value, done } = await reader.read();
          if (done) {
            return;
          }
          for (const data of parser.push(value)) {
            const event = parseEvent(data);
            if (event) {
              onEvent(event);
            }
          }
        }
      } catch (error) {
        throw failure('/v1/events', error);
      }
    },
  };
}

function parseEvent(data: string): AuditEvent | null {
  try {
    return parseAuditEvent(JSON.parse(data) as unknown);
  } catch {
    return null;
  }
}
