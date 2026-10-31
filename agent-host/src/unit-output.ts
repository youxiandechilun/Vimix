import type { Kernel } from "@local/agent-foundation";
import { recoveryProgressText } from "./unit-recovery-progress.js";

type EventSource = Pick<Kernel["store"], "eventCursor" | "replay">;
const TRACE_LIMIT = 256;
const TRACE_STATUSES = new Set(["pending", "queued", "running", "waiting", "completed", "failed", "cancelled", "interrupted",
  "approved", "denied", "accepted", "rejected", "done", "started", "settled", "error", "success"]);

/** Page persisted events without retaining their bodies; diagnostics contain identifiers and fixed states only. */
export function collectUnitOutput(source: EventSource, runId: string): { finalText: string; trace: string } {
  let finalText = "";
  const trace: string[] = [];
  const watermark = source.eventCursor(runId);
  let cursor = 0;
  while (cursor < watermark) {
    const events = source.replay(runId, cursor, 128, watermark, 512 * 1024);
    let advanced = false;
    for (const event of events) {
      if (event.seq === null || event.seq <= cursor || event.seq > watermark) continue;
      cursor = event.seq;
      advanced = true;
      const data = event.data;
      const recoveryText = recoveryProgressText(event);
      if (recoveryText) trace.push(`${event.type}:${recoveryText}`);
      if (event.type.startsWith("tool.") || event.type.startsWith("approval.") || event.type === "run.status") {
        let name = identifier(data.name ?? data.tool);
        const args = data.args as { skillId?: unknown } | undefined;
        if (event.type === "tool.requested" && name === "skill_load" && typeof args?.skillId === "string"
          && /^[a-z0-9-]{3,64}$/.test(args.skillId)) name += `(${args.skillId})`;
        const candidate = data.status ?? data.reason;
        const status = typeof candidate === "string" && TRACE_STATUSES.has(candidate) ? candidate : "";
        // Tool errors can contain media URLs, credentials or arbitrary source text.
        const failed = event.type === "tool.settled" && data.isError === true ? ":failed" : "";
        trace.push(`${event.type}:${name}:${status}${failed}`);
      }
      if (trace.length > TRACE_LIMIT) trace.splice(0, trace.length - TRACE_LIMIT);
      if (event.type === "assistant.message.committed") {
        const message = data.message as { content?: { type: string; text?: string }[] } | undefined;
        const text = (message?.content ?? []).filter(part => part.type === "text").map(part => part.text ?? "").join("");
        if (text.trim()) finalText = text;
      }
    }
    if (!advanced) break;
  }
  return { finalText, trace: trace.join(" | ") };
}

function identifier(value: unknown): string {
  return typeof value === "string" && /^[A-Za-z0-9_.-]{1,80}$/.test(value) ? value : "";
}
