/** Public execution facts only; never contains model reasoning, raw arguments or tool output. */
export interface ChatProcessActivity {
  id: string;
  label: string;
  status: "RUNNING" | "DONE" | "FAILED";
  elapsedMs: number;
}

export interface ChatProcessShot {
  shotNo: number;
  durationSec: number | null;
  visual: string;
  action: string;
  copy: string;
  subtitle: string;
  audioNote: string;
  state: "WRITING" | "SAVED";
}

export interface ChatProcessDraft {
  title: string | null;
  targetDurationSec: number | null;
  savedShots: number;
  durationSec: number;
  complete: boolean;
  shots: ChatProcessShot[];
}

export interface ChatProcess {
  activities: ChatProcessActivity[];
  draft: ChatProcessDraft | null;
}
