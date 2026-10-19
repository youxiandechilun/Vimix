import { api } from "@/api";
import { parseAccessConfig, parseDevMailbox } from "./contracts";
import type { AccessConfig, AccessMethod, ChannelInput, DevMail, MessageChannel, PolicyRow } from "./types";

export const getAccess = (signal?: AbortSignal): Promise<AccessConfig> => api.get("/access", { signal, parse: parseAccessConfig });
export const getDevMailbox = (signal?: AbortSignal): Promise<DevMail[]> => api.get("/dev-mailbox", { signal, parse: parseDevMailbox });
export const updateMethod = (method: AccessMethod, enabled: boolean, reason: string): Promise<AccessConfig> =>
  api.post(`/access/methods/${method}`, { enabled, reason }, { parse: parseAccessConfig });
export const updateChannel = (channel: MessageChannel, input: ChannelInput): Promise<AccessConfig> =>
  api.put(`/access/channels/${channel}`, input, { parse: parseAccessConfig });
export const testChannel = (channel: MessageChannel, target: string): Promise<AccessConfig> =>
  api.post(`/access/channels/${channel}/test?target=${encodeURIComponent(target)}`, {}, { parse: parseAccessConfig });
export const updatePolicy = (policy: PolicyRow, reason: string): Promise<AccessConfig> =>
  api.put(`/access/policy?reason=${encodeURIComponent(reason)}`, policy, { parse: parseAccessConfig });
