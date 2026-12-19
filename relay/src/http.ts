/** A request the relay won't carry out, and the word the phone is told. */
export class Refusal extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
    readonly details: Record<string, unknown> = {},
  ) {
    super(code);
  }
}

export function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "content-type": "application/json", "cache-control": "no-store" },
  });
}

const DEVICE_ID = /^[a-z2-7]{52}$/;
const RANDOM_ID = /^[A-Za-z0-9_-]{22}$/;

/** A phone's id: the Base32 of the SHA-256 of its public signing key. */
export const isDeviceId = (value: unknown): value is string => typeof value === "string" && DEVICE_ID.test(value);

/** An invite's, channel's or envelope's id: 128 random bits as Base64url. */
export const isRandomId = (value: unknown): value is string => typeof value === "string" && RANDOM_ID.test(value);

export const isText = (value: unknown, max: number): value is string =>
  typeof value === "string" && value.length > 0 && value.length <= max;

export const isObject = (value: unknown): value is Record<string, unknown> =>
  typeof value === "object" && value !== null && !Array.isArray(value);

export const malformed = () => new Refusal(400, "malformed");

/** Reads a whole body, refusing one that is too large before reading it where it says its length. */
export async function readBody(request: Request, max: number): Promise<ArrayBuffer> {
  if (Number(request.headers.get("content-length") ?? 0) > max) throw new Refusal(413, "too_large");
  const body = await request.arrayBuffer();
  if (body.byteLength > max) throw new Refusal(413, "too_large");
  return body;
}

export function parseObject(body: ArrayBuffer): Record<string, unknown> {
  if (body.byteLength === 0) return {};
  let value: unknown;
  try {
    value = JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(body));
  } catch {
    throw malformed();
  }
  if (!isObject(value)) throw malformed();
  return value;
}
