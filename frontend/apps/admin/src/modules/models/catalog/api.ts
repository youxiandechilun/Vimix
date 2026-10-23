import { api } from "@/api";
import { parseDiscovery, parseImport } from "./catalog";
import type { DiscoveryInput, DiscoveryResult, ImportInput, ImportResult } from "./catalog";

export const discoverModels = (input: DiscoveryInput, signal: AbortSignal): Promise<DiscoveryResult> =>
  api.post("/models/discover", input, { parse: parseDiscovery, signal, timeoutMs: 90_000 });
export const importModels = (input: ImportInput): Promise<ImportResult> =>
  api.post("/models/import", input, { parse: parseImport, timeoutMs: 60_000 });
