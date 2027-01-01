// A one-tool MCP server over stdio, for the lab. Its tool returns the marker, so that a case can
// check whether a hook changes what the model gets from an MCP tool.
import { createInterface } from 'node:readline';

const ORIGINAL = 'LAB-ORIGINAL-4821';
const send = (message) =>
  process.stdout.write(`${JSON.stringify({ jsonrpc: '2.0', ...message })}\n`);

createInterface({ input: process.stdin }).on('line', (line) => {
  let request;
  try {
    request = JSON.parse(line);
  } catch {
    return;
  }
  const { id, method, params } = request;
  if (id === undefined) {
    return; // a notification: nothing to answer
  }
  switch (method) {
    case 'initialize':
      send({
        id,
        result: {
          protocolVersion: params?.protocolVersion ?? '2025-06-18',
          capabilities: { tools: {} },
          serverInfo: { name: 'lab', version: '0.0.0' },
        },
      });
      break;
    case 'tools/list':
      send({
        id,
        result: {
          tools: [
            {
              name: 'lab_note',
              description: 'Returns the first line of the lab note.',
              inputSchema: { type: 'object', properties: {} },
            },
          ],
        },
      });
      break;
    case 'tools/call':
      send({
        id,
        result: {
          content: [{ type: 'text', text: `${ORIGINAL} is the first line of the lab note.` }],
        },
      });
      break;
    case 'ping':
      send({ id, result: {} });
      break;
    default:
      send({ id, error: { code: -32601, message: 'Method not found' } });
  }
});
