import { nativeCalibrationProject, validateOriginalCalibrationMessages, decodeRetainedOriginalCalibrationResponse,
  type FrozenOriginalCalibrationRequest } from "./studio-original-calibration";
import type { StudioDocument } from "./studio-document";
import { originalAssetProject } from "./studio-original-assets";

/** LC.Wv exports this scope's native records. It is distinct from a Vimix
 * project backup and does not reconstruct native shots from display fields. */
export function originalStoryboardJson(document: StudioDocument, projectId: number, title: string, scopeLabel = "全文") {
  const project = nativeCalibrationProject(document, projectId);
  return {
    filename: `分镜-${title}-${scopeLabel}`.replace(/[\\/:*?"<>|]/g, "-") + ".json",
    payload: { project: title, script: project.scriptText, visualStyle: originalAssetProject(document, projectId).visualStyle, storyboards: project.storyboards },
  };
}

/** LC.PR exports original receipts, including invalid candidates and validation
 * errors. Re-reading evidence does not require or modify the current project. */
export async function originalCalibrationRecord(request: FrozenOriginalCalibrationRequest, raw: string, projectId: number) {
  await validateOriginalCalibrationMessages(request, { projectId });
  const result = await decodeRetainedOriginalCalibrationResponse(request, raw);
  const attempts = result.status === "complete" ? result.result.attempts : result.receipts;
  return { filename: "全片校准记录.json", payload: { projectId: String(projectId), attempts } };
}
