import { computed, onScopeDispose, ref, watch, type Ref } from "vue";
import { workbenchApi } from "@/api/modules";
import { errorMessage, getToken } from "@/api/http";
import type { TaskResultRecovery, TaskView } from "@/types/content";

export interface StudioResultRecoveryOptions {
  ownerId: Readonly<Ref<number | null>>;
  projectId: Readonly<Ref<number | null>>;
  ready: Readonly<Ref<boolean>>;
  tasks: Readonly<Ref<TaskView[]>>;
  /** Only tasks belonging to the current missing video runs may be checked. */
  eligibleTaskIds: Readonly<Ref<Set<number>>>;
  refresh(): Promise<unknown>;
  onError?(message: string): void;
  transport?: { recover(taskId: number): Promise<TaskResultRecovery> };
  pollIntervalMs?: number;
  mediaLabel?: "视频" | "设定图";
}

type Outcome = "RECOVERED" | "UNAVAILABLE" | "PENDING";
const active = new Set(["RUNNING", "QUEUED", "UNKNOWN", "CANCEL_REQUESTED"]);
const statuses = new Set(["RECOVERED", "RUNNING", "UNKNOWN", "FAILED", "CHECKING", "UNAVAILABLE"]);
const pending = new Set(["RUNNING", "UNKNOWN", "CHECKING"]);

function verify(response: TaskResultRecovery, task: TaskView, label="视频"): TaskResultRecovery {
  if (!response || response.taskId !== task.id || !Array.isArray(response.items) || !response.items.length
    || response.items.length > 1000) throw Error(`原${label}找回响应与当前任务不一致，未重新生成`);
  const seen = new Set<number>(), steps = new Set(task.steps.map(step => step.stepNo));
  for (const item of response.items) {
    if (!item || !Number.isSafeInteger(item.stepNo) || item.stepNo < 1 || seen.has(item.stepNo)
      || steps.size > 0 && !steps.has(item.stepNo) || !statuses.has(item.status)
      || item.status === "RECOVERED" && (!Number.isSafeInteger(item.candidateId) || (item.candidateId ?? 0) < 1)
      || item.candidateId !== null && (!Number.isSafeInteger(item.candidateId) || item.candidateId < 1))
      throw Error(`原${label}找回响应不完整，原请求仍需核实，未重新生成`);
    seen.add(item.stepNo);
  }
  const failedMedia = task.steps.filter(step => ["VIDEO", "IMAGE"].includes(step.stepType) && step.status === "FAILED");
  const recoverable = failedMedia.filter(step => step.errorCode === "MEDIA_RECONCILIATION_EXPIRED");
  // Legacy task views may omit error codes. A short response must not authorize
  // a second paid request while another original media unit is still unknown.
  if ((recoverable.length ? recoverable : failedMedia).some(step => !seen.has(step.stepNo)))
    throw Error(`原${label}找回响应缺少部分待核实步骤，原请求仍需核实，未重新生成`);
  return response;
}

/** Query/download the original media request only. No generation or quote API is
 * available here. Automatic checks require an explicit active-flow call and are
 * limited to one check per task in this controller session. */
export function useStudioResultRecovery(options: StudioResultRecoveryOptions) {
  const label=options.mediaLabel??"视频";
  const api = options.transport ?? { recover: (taskId: number) => workbenchApi.recoverTaskResults(taskId) };
  const running = ref(false), status = ref(""), error = ref("");
  const outcomes = ref<Record<number, Outcome>>({});
  const attempted = new Set<number>();
  let version = 0, disposed = false, resetting = false, inFlight: Promise<boolean> | undefined, sessionToken = getToken();
  let pollTimer: ReturnType<typeof setTimeout> | undefined, readInFlight: Promise<unknown> | undefined, readFailures = 0;
  const pollingPaused = ref(false);
  const eligible = computed(() => [...new Map(options.tasks.value.filter(task => options.eligibleTaskIds.value.has(task.id)
    && Number.isSafeInteger(task.id) && task.id > 0 && !task.isDev && !active.has(task.status)
    && (task.canRecoverResult === true || task.recoveryInProgress === true)).map(task => [task.id, task])).values()]);
  const available = computed(() => !!options.ownerId.value && !!options.projectId.value && options.ready.value
    && eligible.value.some(task => outcomes.value[task.id] !== "UNAVAILABLE"));
  // A failed business task can still have an accepted upstream media request.
  // Only an explicit, verified FAILED/UNAVAILABLE response clears this guard.
  const blocked = computed(() => eligible.value.some(task => !outcomes.value[task.id] || outcomes.value[task.id] === "PENDING"));
  const observing = computed(() => !!options.ownerId.value && !!options.projectId.value && options.ready.value
    && (running.value || eligible.value.some(task => task.recoveryInProgress === true)));
  function report(message: string) { error.value = message; options.onError?.(message); }
  function current() {
    const captured = version, owner = options.ownerId.value, project = options.projectId.value, token = getToken();
    return () => !disposed && captured === version && options.ready.value && owner === options.ownerId.value
      && project === options.projectId.value && token === getToken();
  }
  function stopPolling() { if (pollTimer) clearTimeout(pollTimer); pollTimer = undefined; }
  function refreshProgress(): Promise<unknown> {
    if (readInFlight) return readInFlight;
    const check = current();
    const operation = Promise.resolve().then(() => options.refresh()).then(result => {
      if (check()) readFailures = 0;
      return result;
    }).finally(() => {
      if (readInFlight === operation) readInFlight = undefined;
    });
    readInFlight = operation;
    return operation;
  }
  function schedulePolling() {
    if (pollTimer || disposed || resetting || !observing.value || pollingPaused.value) return;
    const check = current();
    pollTimer = setTimeout(async () => {
      pollTimer = undefined;
      if (!check() || !observing.value || pollingPaused.value) return;
      try {
        await refreshProgress(); if (!check()) return; readFailures = 0;
      } catch {
        if (!check()) return;
        if (++readFailures >= 3) {
          pollingPaused.value = true;
          status.value = "原任务进度读取失败，自动刷新已暂停，请手动找回重试";
          report(status.value);
        }
      } finally { if (check()) schedulePolling(); }
    }, Math.max(1, options.pollIntervalMs ?? 3000));
  }
  async function inspect(tasks: TaskView[], check: () => boolean): Promise<boolean> {
    let allRecovered = true;
    for (const task of tasks) {
      if (!check()) return false;
      // A queued check must not follow a task that has left the current input.
      if (!eligible.value.some(item => item.id === task.id)) continue;
      attempted.add(task.id);
      status.value = `正在按原请求找回缺失${label}，不重新生成`;
      try {
        const response = await api.recover(task.id);
        if (!check()) return false;
        const checked = verify(response, task,label);
        const waiting = checked.items.some(item => pending.has(item.status));
        const recovered = checked.items.every(item => item.status === "RECOVERED");
        outcomes.value = { ...outcomes.value, [task.id]: waiting ? "PENDING" : recovered ? "RECOVERED" : "UNAVAILABLE" };
        await refreshProgress();
        if (!check()) return false;
        allRecovered &&= recovered;
      } catch (cause) {
        if (!check()) return false;
        outcomes.value = { ...outcomes.value, [task.id]: "PENDING" };
        allRecovered = false;
        report(errorMessage(cause));
      }
    }
    if (!check()) return false;
    status.value = blocked.value ? `原${label}仍在生成或下载中，可稍后重试找回`
      : allRecovered ? `缺失${label}已找回` : `原请求已核实，部分${label}未能找回`;
    return allRecovered && eligible.value.every(task => outcomes.value[task.id] === "RECOVERED");
  }
  function run(automatic: boolean): Promise<boolean> {
    if (sessionToken !== getToken()) {
      resetting = true;
      stopPolling(); readInFlight = undefined; readFailures = 0; pollingPaused.value = false;
      version++; inFlight = undefined; running.value = false; status.value = ""; error.value = "";
      outcomes.value = {}; attempted.clear(); sessionToken = getToken();
      resetting = false;
    }
    if (inFlight) return inFlight;
    if (!options.ready.value || !options.ownerId.value || !options.projectId.value) return Promise.resolve(false);
    const tasks = eligible.value.filter(task => !automatic || !attempted.has(task.id));
    if (!tasks.length) return Promise.resolve(eligible.value.every(task => outcomes.value[task.id] === "RECOVERED"));
    const check = current();
    readFailures = 0; pollingPaused.value = false; running.value = true; error.value = "";
    const operation = inspect(tasks, check).finally(() => {
      if (inFlight === operation) {
        resetting = !check();
        inFlight = undefined; running.value = false;
        if (resetting) { stopPolling(); readInFlight = undefined; status.value = ""; error.value = ""; outcomes.value = {}; attempted.clear(); sessionToken = getToken(); }
        resetting = false;
      }
    });
    inFlight = operation;
    return operation;
  }
  watch([options.ownerId, options.projectId, options.ready], () => {
    resetting = true;
    stopPolling(); readInFlight = undefined; readFailures = 0; pollingPaused.value = false;
    version++; inFlight = undefined; running.value = false; status.value = ""; error.value = "";
    outcomes.value = {}; attempted.clear(); sessionToken = getToken();
    resetting = false;
  }, { flush: "sync" });
  // A pre-existing recovery lease is observed with reads only. Browsing or
  // reopening the page never POSTs another recovery or paid generation.
  watch([running, () => eligible.value.filter(task => task.recoveryInProgress === true), pollingPaused, options.ready], () => {
    stopPolling(); schedulePolling();
  }, { immediate: true, flush: "sync" });
  onScopeDispose(() => { disposed = true; version++; inFlight = undefined; stopPolling(); readInFlight = undefined; });
  return { available, running, status, error, blocked, pollingPaused, recover: () => run(false), attemptAutomatic: () => run(true) };
}
