type Operation = "quick-plan" | "outline-video";
const memory = new Map<string, string>();
const key = (operation: Operation, owner: number, project: number) => `vimix.workbench.workflow.v1.${owner}.${project}.${operation}`;

export function readWorkflow<T>(operation: Operation, owner: number, project: number): T | null {
  const name = key(operation, owner, project);
  try {
    const raw = memory.get(name) ?? localStorage.getItem(name);
    if (!raw || raw.length > 24_000) return null;
    return JSON.parse(raw) as T;
  } catch { return null; }
}

export function saveWorkflow(operation: Operation, owner: number, project: number, value: unknown): void {
  const name = key(operation, owner, project);
  const raw = JSON.stringify(value);
  memory.set(name, raw);
  try { localStorage.setItem(name, raw); } catch { /* Current-window retries retain the same request. */ }
}
