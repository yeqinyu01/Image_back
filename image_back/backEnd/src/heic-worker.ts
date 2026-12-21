import { parentPort, workerData } from 'node:worker_threads';
import decode from 'heic-decode';

/**
 * Dedicated worker entry for HEVC-compressed HEIF/HEIC photos. heic-decode
 * performs its CPU-heavy libheif work synchronously, so decoding on the HTTP
 * event loop would stall every other request. The parent terminates this
 * worker after one image, bounding both work and retained WASM memory.
 *
 * Only erasable TypeScript is used here so Node 24 can also run this source
 * directly under Vitest; the build emits the same file as JavaScript.
 */
interface HeicWorkerInput {
  imageBackHeicWorker: true;
  buffer: Uint8Array;
}

interface HeicWorkerSuccess {
  ok: true;
  width: number;
  height: number;
  data: Uint8ClampedArray;
}

interface HeicWorkerFailure {
  ok: false;
  errorName: string;
}

if (!parentPort) throw new Error('HEIC decoder worker requires a parent port');
const port = parentPort;
const input = workerData as HeicWorkerInput;

try {
  const decoded = await decode({
    buffer: Buffer.from(input.buffer.buffer, input.buffer.byteOffset, input.buffer.byteLength),
  });
  const response: HeicWorkerSuccess = {
    ok: true,
    width: decoded.width,
    height: decoded.height,
    data: decoded.data,
  };
  port.postMessage(response, [decoded.data.buffer as ArrayBuffer]);
} catch (error) {
  // Decoder errors can quote encoded metadata or host paths. The parent only
  // needs a fixed failure category for diagnostics; never relay the raw text.
  const response: HeicWorkerFailure = {
    ok: false,
    errorName: error instanceof Error ? error.name : 'Error',
  };
  port.postMessage(response);
}
