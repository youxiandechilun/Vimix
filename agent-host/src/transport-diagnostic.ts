/** Fixed transport categories only. Never copy an exception message, URL, headers or stderr into a diagnostic. */
const PHASES = ["setup", "socket", "bind", "connect", "tls", "send-headers", "expect-continue", "send-body",
  "response-headers", "response-body", "output", "unknown"] as const;
const KINDS = ["timeout", "connection-reset", "connection-refused", "broken-pipe", "tls-certificate", "tls",
  "remote-closed", "http-protocol", "socket", "unknown", "aborted", "dns"] as const;
export type TransportPhase = typeof PHASES[number];
export type TransportFailureKind = typeof KINDS[number];

export interface TransportDiagnostic {
  readonly transport: "fetch" | "curl" | "native";
  readonly phase: TransportPhase;
  readonly kind: TransportFailureKind;
  readonly exitCode: number | null;
  readonly attempts: number | null;
  readonly elapsedMs: number | null;
  readonly uploadedBytes: number | null;
  readonly receivedBytes: number | null;
}

type NativeDiagnostic = Pick<TransportDiagnostic, "phase" | "kind" | "attempts" | "elapsedMs" | "uploadedBytes" | "receivedBytes">;

function record(value: unknown): value is Record<string, unknown> {
  return value !== null && typeof value === "object" && !Array.isArray(value);
}

function count(value: unknown): value is number {
  return typeof value === "number" && Number.isSafeInteger(value) && value >= 0;
}

/** Native helper stderr is untrusted: only this bounded, exact schema is admitted. */
export function parseNativeDiagnostic(stderr: string): NativeDiagnostic | null {
  for (const line of stderr.slice(0, 4096).split(/\r?\n/)) {
    if (!line.startsWith("VIMIX_NATIVE_FAILURE ")) continue;
    try {
      const value: unknown = JSON.parse(line.slice("VIMIX_NATIVE_FAILURE ".length));
      if (!record(value) || !PHASES.includes(value.phase as TransportPhase) || !KINDS.includes(value.kind as TransportFailureKind)
        || !count(value.attempts) || value.attempts > 2 || !count(value.elapsedMs)
        || !count(value.uploadedBytes) || !count(value.receivedBytes)) continue;
      return { phase: value.phase as TransportPhase, kind: value.kind as TransportFailureKind,
        attempts: value.attempts, elapsedMs: value.elapsedMs, uploadedBytes: value.uploadedBytes, receivedBytes: value.receivedBytes };
    } catch { /* Arbitrary stderr remains private and is not used as an error message. */ }
  }
  return null;
}

export class DirectTransportError extends Error {
  constructor(message: string, readonly diagnostic: TransportDiagnostic) { super(message); }
}

export function directDiagnostic(transport: "native" | "curl", code: number | string,
  native: NativeDiagnostic | null): TransportDiagnostic {
  const exitCode = typeof code === "number" && Number.isSafeInteger(code) ? code : null;
  if (native) return { transport, ...native, exitCode };
  const curlKinds: Readonly<Record<number, TransportFailureKind>> = { 6: "dns", 7: "socket", 18: "remote-closed",
    28: "timeout", 35: "tls", 51: "tls-certificate", 52: "remote-closed", 55: "socket", 56: "socket", 60: "tls-certificate" };
  const kind = transport === "curl" ? curlKinds[exitCode ?? -1] ?? "unknown" : "unknown";
  return { transport, phase: code === "start" ? "setup" : code === "headers" || code === "status" ? "response-headers" : "unknown",
    kind, exitCode, attempts: null, elapsedMs: null, uploadedBytes: null, receivedBytes: null };
}

/** Node fetch exposes typed cause codes; deliberately ignore all arbitrary error text. */
export function transportDiagnostic(error: unknown, phase: TransportPhase): TransportDiagnostic {
  if (error instanceof DirectTransportError) return { ...error.diagnostic };
  let code: unknown;
  let cursor: unknown = error;
  for (let depth = 0; depth < 3 && record(cursor); depth++) {
    if (cursor instanceof DirectTransportError) return { ...cursor.diagnostic };
    if (typeof cursor.code === "string") { code = cursor.code; break; }
    cursor = cursor.cause;
  }
  const categories: Readonly<Record<string, TransportFailureKind>> = {
    UND_ERR_CONNECT_TIMEOUT: "timeout", UND_ERR_HEADERS_TIMEOUT: "timeout", UND_ERR_BODY_TIMEOUT: "timeout",
    ETIMEDOUT: "timeout", ECONNRESET: "connection-reset", ECONNREFUSED: "connection-refused", EPIPE: "broken-pipe",
    ENOTFOUND: "dns", EAI_AGAIN: "dns", UND_ERR_SOCKET: "socket", ABORT_ERR: "aborted",
    CERT_HAS_EXPIRED: "tls-certificate", UNABLE_TO_VERIFY_LEAF_SIGNATURE: "tls-certificate",
    DEPTH_ZERO_SELF_SIGNED_CERT: "tls-certificate", ERR_TLS_CERT_ALTNAME_INVALID: "tls-certificate",
  };
  const kind = typeof code === "string" && Object.hasOwn(categories, code) ? categories[code] ?? "unknown" : "unknown";
  return { transport: "fetch", phase: code === "UND_ERR_CONNECT_TIMEOUT" || kind === "connection-refused" || kind === "dns" ? "connect"
    : kind === "tls-certificate" ? "tls" : phase,
    kind, exitCode: null, attempts: null, elapsedMs: null, uploadedBytes: null, receivedBytes: null };
}
