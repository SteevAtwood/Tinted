import { createServer, type IncomingMessage, type Server, type ServerResponse } from 'node:http';
import type { AddressInfo } from 'node:net';
import { afterEach, describe, expect, it } from 'vitest';
import { CoreRequestError, createCoreClient, parseAuditEvent, SseParser } from './coreClient';

type Handler = (req: IncomingMessage, res: ServerResponse) => void;

const servers: Server[] = [];

async function serve(handler: Handler) {
  const server = createServer(handler);
  servers.push(server);
  await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
  const { port } = server.address() as AddressInfo;
  return createCoreClient({ port, token: 'secret-token', pid: 1, version: 'v' });
}

const json = (res: ServerResponse, body: unknown, status = 200) => {
  res.writeHead(status, { 'Content-Type': 'application/json' });
  res.end(JSON.stringify(body));
};

const STATUS = {
  mode: 'ON',
  policyId: 'default',
  ruleCount: 218,
  maxInputBytes: 1048576,
  allowlistSize: 0,
};

const EVENT = {
  id: 3,
  timestamp: '2026-11-01T12:00:00Z',
  source: 'CLIPBOARD',
  action: 'REDACT',
  findings: [{ ruleId: 'r', category: 'c', severity: 'HIGH', fingerprint: 'f', action: 'REDACT' }],
  durationMicros: 9,
};

afterEach(async () => {
  for (const server of servers.splice(0)) {
    server.closeAllConnections();
    await new Promise((resolve) => server.close(resolve));
  }
});

describe('core client', () => {
  it('sends the token and no Origin', async () => {
    let seen: IncomingMessage['headers'] = {};
    const client = await serve((req, res) => {
      seen = req.headers;
      json(res, { status: 'ok', version: '1', mode: 'OFF' });
    });

    await expect(client.health()).resolves.toEqual({ mode: 'OFF', version: '1' });
    expect(seen['authorization']).toBe('Bearer secret-token');
    expect(seen['origin']).toBeUndefined();
  });

  it('posts the mode and parses the new status', async () => {
    let body = '';
    let method = '';
    const client = await serve((req, res) => {
      method = req.method ?? '';
      req.on('data', (chunk: Buffer) => (body += chunk.toString()));
      req.on('end', () => json(res, { ...STATUS, mode: 'OFF' }));
    });

    const status = await client.setMode('OFF');

    expect(method).toBe('POST');
    expect(JSON.parse(body)).toEqual({ mode: 'OFF' });
    expect(status.mode).toBe('OFF');
  });

  it('maps rule names by id and skips malformed entries', async () => {
    const client = await serve((_req, res) =>
      json(res, { rules: [{ id: 'a', name: 'A key' }, { id: 'b' }] }),
    );

    await expect(client.ruleNames()).resolves.toEqual({ a: 'A key' });
  });

  it('checks text and keeps only the fields it knows', async () => {
    let body = '';
    let url = '';
    const client = await serve((req, res) => {
      url = req.url ?? '';
      req.on('data', (chunk: Buffer) => (body += chunk.toString()));
      req.on('end', () =>
        json(res, {
          action: 'REDACT',
          findings: [{ ruleId: 'r', fingerprint: 'f', action: 'WARN', start: 1, end: 2 }],
          redactedText: 'clean text',
          policyId: 'default',
        }),
      );
    });

    const result = await client.check('some text');

    expect(url).toBe('/v1/check');
    expect(JSON.parse(body)).toEqual({ text: 'some text', source: 'CLIPBOARD' });
    expect(result).toEqual({
      action: 'REDACT',
      findings: [{ ruleId: 'r', fingerprint: 'f', action: 'WARN' }],
      redactedText: 'clean text',
      skipped: false,
    });
  });

  it('redacts through its own endpoint, and reports no text when there is none', async () => {
    let url = '';
    const client = await serve((req, res) => {
      url = req.url ?? '';
      json(res, { action: 'ALLOW', findings: [] });
    });

    const result = await client.redact('text');

    expect(url).toBe('/v1/redact');
    expect(result.redactedText).toBeNull();
  });

  it('says when a paused core scanned nothing', async () => {
    const client = await serve((_req, res) =>
      json(res, { action: 'ALLOW', findings: [], skipped: true }),
    );

    await expect(client.check('text')).resolves.toMatchObject({ skipped: true });
  });

  it('reports the status of a refused check and never quotes the text', async () => {
    const client = await serve((_req, res) => json(res, { error: { code: 'too_large' } }, 413));

    const error = await client.check('CANARY-TEXT').catch((e: unknown) => e);

    expect(error).toMatchObject({ status: 413, reason: 'offline' });
    expect((error as Error).message.includes('CANARY-TEXT')).toBe(false);
  });

  it('refuses a check body with the wrong shape', async () => {
    const client = await serve((_req, res) => json(res, { action: 'NOPE', findings: [] }));

    await expect(client.check('text')).rejects.toBeInstanceOf(CoreRequestError);
  });

  it('allows a fingerprint and reports whether it was new', async () => {
    let body = '';
    let url = '';
    const client = await serve((req, res) => {
      url = req.url ?? '';
      req.on('data', (chunk: Buffer) => (body += chunk.toString()));
      req.on('end', () => json(res, { added: true, size: 1 }));
    });

    await expect(client.allow('0123456789abcdef')).resolves.toBe(true);

    expect(url).toBe('/v1/allowlist');
    expect(JSON.parse(body)).toEqual({ fingerprint: '0123456789abcdef' });
  });

  it('reports a refused connection as offline', async () => {
    const client = createCoreClient({ port: 1, token: 't', pid: 1, version: 'v' });

    await expect(client.health()).rejects.toMatchObject({ reason: 'offline' });
  });

  it('reports a 503 as not responding', async () => {
    const client = await serve((_req, res) => json(res, { error: { code: 'busy' } }, 503));

    await expect(client.status()).rejects.toMatchObject({ reason: 'timeout' });
  });

  it('reports a 401 as offline', async () => {
    const client = await serve((_req, res) => json(res, {}, 401));

    await expect(client.health()).rejects.toMatchObject({ reason: 'offline' });
  });

  it('reports a core that never answers as not responding', async () => {
    const client = await serve(() => undefined);

    await expect(client.health()).rejects.toMatchObject({ reason: 'timeout' });
  });

  it('refuses a health body with the wrong shape without quoting it', async () => {
    const client = await serve((_req, res) => json(res, { status: 'ok', mode: 'CANARY-VALUE' }));

    const error = await client.health().catch((e: unknown) => e);

    expect(error).toBeInstanceOf(CoreRequestError);
    expect((error as Error).message.includes('CANARY-VALUE')).toBe(false);
  });

  it('never puts the token in an error message', async () => {
    const client = await serve((_req, res) => json(res, {}, 500));

    const error = await client.status().catch((e: unknown) => e);

    expect((error as Error).message.includes('secret-token')).toBe(false);
  });

  it('delivers events from the stream until it ends', async () => {
    const client = await serve((_req, res) => {
      res.writeHead(200, { 'Content-Type': 'text/event-stream' });
      res.write(': connected\n\n');
      res.write(`id: 3\nevent: audit\ndata: ${JSON.stringify(EVENT)}\n\n`);
      res.write(': ping\n\n');
      res.end('data: {"not":"an event"}\n\n');
    });
    const events: unknown[] = [];

    await client.streamEvents(new AbortController().signal, (event) => events.push(event));

    expect(events).toEqual([
      {
        id: 3,
        timestamp: EVENT.timestamp,
        source: 'CLIPBOARD',
        action: 'REDACT',
        findings: [{ ruleId: 'r', fingerprint: 'f', action: 'REDACT' }],
      },
    ]);
  });

  it('rejects when the stream is refused', async () => {
    const client = await serve((_req, res) => json(res, { error: {} }, 503));

    await expect(
      client.streamEvents(new AbortController().signal, () => undefined),
    ).rejects.toBeInstanceOf(CoreRequestError);
  });
});

describe('SseParser', () => {
  it('joins an event split across chunks', () => {
    const parser = new SseParser();

    expect(parser.push('data: {"a"')).toEqual([]);
    expect(parser.push(':1}\n')).toEqual([]);
    expect(parser.push('\n')).toEqual(['{"a":1}']);
  });

  it('handles CRLF and ignores comments and other fields', () => {
    const parser = new SseParser();

    expect(parser.push(': ping\r\n\r\nid: 1\r\nevent: audit\r\ndata: x\r\n\r\n')).toEqual(['x']);
  });

  it('refuses a frame that never ends', () => {
    const parser = new SseParser();

    expect(() => parser.push('x'.repeat(16 * 1024 * 1024 + 1))).toThrow(CoreRequestError);
  });
});

describe('parseAuditEvent', () => {
  it.each([
    ['null', null],
    ['a bad action', { ...EVENT, action: 'NOPE' }],
    ['findings that are not a list', { ...EVENT, findings: 'x' }],
    ['a finding without a fingerprint', { ...EVENT, findings: [{ ruleId: 'r' }] }],
  ])('returns null for %s', (_name, value) => {
    expect(parseAuditEvent(value)).toBeNull();
  });

  it('keeps only the fields it knows, so unknown data never travels further', () => {
    const event = parseAuditEvent({ ...EVENT, text: 'CANARY' });

    expect(JSON.stringify(event).includes('CANARY')).toBe(false);
  });
});
