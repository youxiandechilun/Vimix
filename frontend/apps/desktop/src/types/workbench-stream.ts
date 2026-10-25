export interface ChatDraftSnapshot {
  projectId: number;
  taskId: number;
  messageId: number;
  revision: number;
  content: string;
  progressText: string;
}

export type WorkbenchStreamEvent =
  | { type: "chat.sync"; projectId: number; drafts: ChatDraftSnapshot[] }
  | ({ type: "chat.snapshot" } & ChatDraftSnapshot)
  | { type: "chat.finished"; projectId: number; taskId: number; messageId: number; status: string };
