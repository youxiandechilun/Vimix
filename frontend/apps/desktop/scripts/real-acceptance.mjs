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
