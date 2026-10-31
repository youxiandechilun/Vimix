import assert from "node:assert/strict";
import { mkdirSync } from "node:fs";
import { dirname, resolve } from "node:path";

export function printHelp(usage, args = process.argv.slice(2)) {
  if (!args.includes("--help")) return;
  console.log(`Usage: ${usage}\n\nExplicit live acceptance against the local Vimix API.\nSet VIMIX_EXISTING_SESSION_TOKEN to an authorized existing session.\nOptional VIMIX_EXPECTED_USER_ID pins the intended account.\nRead scripts/README.md for preconditions, writes and model-cost boundaries.\nNo live requests are made by --help.`);
  process.exit(0);
}

export function outputPath(root, relativePath) {
  const target = resolve(root, relativePath);
  mkdirSync(dirname(target), { recursive: true });
  return target;
}

/** Shared input rules for opt-in live acceptance; no database or implicit login access. */
export function positiveId(value, label) {
  const id = typeof value === "number" ? value : typeof value === "string" && /^[1-9]\d*$/.test(value) ? Number(value) : NaN;
  assert.ok(Number.isSafeInteger(id) && id > 0, `Pass a positive safe integer for ${label}`);
  return id;
}

export function existingSessionToken(environment = process.env) {
  const token = environment.VIMIX_EXISTING_SESSION_TOKEN;
  assert.ok(typeof token === "string" && token.length > 0 && token.length <= 8192 && !/[\s\x00-\x1f\x7f]/.test(token),
    "Set VIMIX_EXISTING_SESSION_TOKEN to an existing authorized session; live scripts do not obtain sessions from SQL or seed accounts");
  return token;
}

export function assertExpectedOwner(profile, environment = process.env) {
  const id = positiveId(profile?.id, "authenticated user ID");
  if (environment.VIMIX_EXPECTED_USER_ID !== undefined)
    assert.equal(id, positiveId(environment.VIMIX_EXPECTED_USER_ID, "VIMIX_EXPECTED_USER_ID"), "The authenticated user differs from the explicitly expected account");
  return id;
}

export function requireExecution(args = process.argv.slice(2)) {
  assert.ok(args.includes("--execute"), "Pass --execute only when the real writes/model costs of this acceptance run are authorized");
}

export function flowStage(args = process.argv.slice(2)) {
  const index = args.indexOf("--through"), stage = index < 0 ? "setup" : args[index + 1];
  assert.ok(["setup", "storyboard", "video"].includes(stage), "--through must be setup, storyboard or video");
  return stage;
}

export function validateFlowPhase(phase, through) {
  const phases = { NEW: 0, SCRIPT: 0, SETUP: 1, STORYBOARD: 2, VIDEO: 3 };
  const stages = { setup: 1, storyboard: 2, video: 3 };
  assert.ok(Object.hasOwn(phases, phase) && Object.hasOwn(stages, through), "The saved acceptance phase or requested stage is invalid");
  assert.ok(phases[phase] <= stages[through], "The saved run is past --through; explicitly authorize its stage before resuming");
}

export function optionValue(args, name) {
  const index = args.indexOf(name);
  if (index < 0) return undefined;
  assert.equal(args.lastIndexOf(name), index, `${name} may only be supplied once`);
  const value = args[index + 1];
  assert.ok(value && !value.startsWith("--"), `${name} requires a value`);
  return value;
}

export function flowOptions(args = process.argv.slice(2)) {
  const seconds = optionValue(args, "--segment-seconds"), expected = optionValue(args, "--expected-shots"), assets = optionValue(args, "--max-assets");
  const segmentSeconds = seconds === undefined ? undefined : positiveId(seconds, "--segment-seconds");
  assert.ok(segmentSeconds === undefined || segmentSeconds <= 30, "--segment-seconds must be 1 to 30");
  return { through: flowStage(args), scriptFile: optionValue(args, "--script-file"), journal: optionValue(args, "--journal"), segmentSeconds,
    expectedShots: expected === undefined ? undefined : positiveId(expected, "--expected-shots"),
    maxAssets: assets === undefined ? undefined : positiveId(assets, "--max-assets"), saveFinal: args.includes("--save-final"), firstFrame: args.includes("--first-frame") };
}

/** A controlled frame must belong to this exact durable shot run, never an unrelated image. */
export function matchingFirstFrameCandidate(messages, run, shot) {
  if (run?.stage !== "image" || run.phase !== "DONE" || run.shotId !== shot.id || !run.candidateId
    || shot.firstFrameSource !== "GENERATED"
    || !shot.firstFrameAssetId || !shot.firstFrameUrl || shot.firstFrameSignature !== run.signature) return null;
  const task = messages.flatMap(message => [message.task, message.chatTask]).find(task => task?.taskType === "GENERATE"
    && task.planVersionId === run.planId && task.status === "SUCCEEDED" && !task.isDev);
  return task?.candidates?.find(candidate => candidate.id === run.candidateId && candidate.shotId === run.backendShotId
    && candidate.kind === "IMAGE" && !candidate.isDev && candidate.url && ["AVAILABLE", "SAVED"].includes(candidate.status)) ?? null;
}

export function matchingFirstFrameAsset(api, candidateId, assetId) {
  const saved = [...api].reverse().find(row => row.method === "POST" && row.path === `/api/v1/candidates/${candidateId}/save` && row.status === 200)?.result;
  if (!saved?.id) return null;
  const moved = saved.movedAssetId ?? [...api].reverse().find(row => row.method === "POST" && row.path === `/api/v1/works/${saved.id}/move-to-assets` && row.status === 200)?.result?.id;
  return moved === assetId ? { workId: saved.id, assetId: moved } : null;
}

/** Normalize the revision-zero API shape before adding settings; never create a partial draft. */
export function configureStudioFlowDocument(value, options, readStudio) {
  const document = readStudio(value);
  assert.equal(document.shots.length, 0, "Do not change segment settings after storyboard generation");
  return readStudio({ ...document, settings: { ...document.settings,
    ...(options.segmentSeconds ? { durationSeconds: options.segmentSeconds } : {}),
    video: { ...document.settings.video, ...(options.segmentSeconds ? { duration: options.segmentSeconds } : {}),
      ...(options.firstFrame ? { referenceMode: "first", carryTail: false } : {}) } } });
}

export function hasStudioSetupReceipt(storage, ownerId, projectId, sourceScript) {
  const read = prefix => { try { return JSON.parse(storage.get(`${prefix}:${ownerId}:${projectId}`) ?? "null"); } catch { return null; } };
  const flow = read("vimix.studio.setup-flow.v1"), pipeline = read("vimix.studio.asset-pipeline.v1"), ai = read("vimix.studio.ai.v1");
  return !!(flow?.sourceScript === sourceScript && ["RUNNING", "PAUSED"].includes(flow.state) && flow.stage !== "READY"
    || pipeline?.sourceScript === sourceScript && ["RUNNING", "PAUSED"].includes(pipeline.state)
      && Array.isArray(pipeline.items) && pipeline.items.some(item => item.state !== "DONE")
    || ai?.sourceScript === sourceScript && ai.request?.clientRequestId);
}

/** A historical final clip is never evidence that this exact film request completed. */
export function matchingFilmCandidate(messages, journal, source) {
  if (!journal || journal.stage !== "DONE" || journal.source !== source || !Number.isSafeInteger(journal.taskId) || !journal.request
    || !Array.isArray(journal.request.items) || !journal.request.items.length || !journal.candidate?.id) return null;
  const task = messages.flatMap(message => [message.task, message.chatTask]).find(task => task?.id === journal.taskId);
  if (!task || task.taskType !== "COMPOSE" || task.status !== "SUCCEEDED" || task.isDev || !Array.isArray(task.candidates)) return null;
  return task.candidates.find(candidate => candidate.id === journal.candidate.id && candidate.kind === "VIDEO" && !candidate.shotId && !candidate.shotNo
    && !candidate.isDev && candidate.url && ["AVAILABLE", "SAVED"].includes(candidate.status)) ?? null;
}
