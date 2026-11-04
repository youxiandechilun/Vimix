import type { LaomaPackResult, LaomaPersistedShot, LaomaRawShot, LaomaSegmentSettings } from "./laoma-kernel.js";
import { LAOMA_DIRECTOR_TEMPLATES, type LaomaDirectorTemplate } from "./laoma-inference-settings";
import type { CreationShot } from "./types";

/** Original client keeps both model atoms and locally packed shots (hC/Rs).
 * Presentation CreationShot objects are deliberately not accepted as an import source.
 */
export interface OriginalStoryboardState {
  version: 1;
  /** Missing on historical original snapshots. Compatible snapshots are authored
   * by Vimix and never claim to be a response from the unavailable private server. */
  provenance?: "LAOMA_ORIGINAL" | "VIMIX_COMPAT";
  sourceScript: string;
  sourceRevision: number;
  template: LaomaDirectorTemplate;
  settings?: LaomaSegmentSettings;
  responseText: string;
  rawShots: LaomaRawShot[];
  packed: LaomaPackResult;
  /** Current native editor shots after an explicit local repair/reorder.
   * The original model reply and its raw/packed snapshots above stay immutable.
   */
  currentShots?: LaomaPersistedShot[];
  /** IDs are attached by the editor, without rewriting either original snapshot. */
  shotIds: string[];
  editorFingerprint: string;
}
const object = (v: unknown): v is Record<string, unknown> => !!v && typeof v === "object" && !Array.isArray(v);
const text = (v: unknown, max: number) => typeof v === "string" && v.length <= max;
const canonical = (value: unknown) => JSON.stringify(value, (_key, item: unknown) => object(item)
  ? Object.fromEntries(Object.keys(item).sort().map(key => [key, item[key]])) : item);
function shots(value: unknown) {
  return Array.isArray(value) && value.length <= 300 && value.every(shot => object(shot)
    && text(shot.title, 20000) && text(shot.sceneName, 20000) && text(shot.visual, 200000)
    && text(shot.dialogue, 200000) && text(shot.prompt, 4000000)
    && typeof shot.durationSeconds === "number" && Number.isFinite(shot.durationSeconds) && shot.durationSeconds > 0
    && Array.isArray(shot.timeline) && shot.timeline.length <= 10000 && shot.timeline.every(beat => object(beat)
      && typeof beat.startSeconds === "number" && Number.isFinite(beat.startSeconds) && beat.startSeconds >= 0
      && typeof beat.endSeconds === "number" && Number.isFinite(beat.endSeconds) && beat.endSeconds > beat.startSeconds
      && text(beat.action, 200000)));
}
export function validateOriginalStoryboardState(value: unknown): asserts value is OriginalStoryboardState {
  if (!object(value) || value.version !== 1 || !text(value.sourceScript, 50000)
    || value.provenance !== undefined && value.provenance !== "LAOMA_ORIGINAL" && value.provenance !== "VIMIX_COMPAT"
    || !Number.isSafeInteger(value.sourceRevision) || Number(value.sourceRevision) < 1
    || !LAOMA_DIRECTOR_TEMPLATES.includes(value.template as LaomaDirectorTemplate)
    || !text(value.responseText, 1000000) || !text(value.editorFingerprint, 1000000) || !shots(value.rawShots) || !object(value.packed)
    || value.packed.version !== 1 || ![10, 15, 30].includes(Number(value.packed.durationSeconds))
    || !shots(value.packed.rawShots) || !shots(value.packed.shots)
    || canonical(value.rawShots) !== canonical(value.packed.rawShots)
    || value.currentShots !== undefined && (!shots(value.currentShots)
      || (value.currentShots as Record<string, unknown>[]).some(shot => typeof shot.id !== "string" || !shot.id || shot.id.length > 100))
    || !Array.isArray(value.shotIds) || value.shotIds.length !== ((value.currentShots ?? value.packed.shots) as unknown[]).length
    || value.shotIds.some(id => typeof id !== "string" || !id.trim() || id.length > 100)
    || new Set(value.shotIds).size !== value.shotIds.length
    || value.currentShots !== undefined && (value.currentShots as Record<string, unknown>[]).some((shot, index) => shot.id !== (value.shotIds as string[])[index]))
    throw Error("原始分镜快照不完整，原草稿已保留");
}

export function originalEditorFingerprint(shots: CreationShot[]): string {
  return canonical(shots.map(({ imageUrl: _image, videoUrl: _video, imageAssetId: _ia, videoAssetId: _va, imageCandidateId: _ic, videoCandidateId: _vc,
    firstFrameAssetId: _frame, firstFrameUrl: _fu, firstFrameSignature: _fs, firstFrameSignatureVersion: _fv, firstFrameSource: _source,
    firstFrameSourceCandidateId: _sc, videoPrompt: _videoPrompt, videoPromptSourceKey: _videoPromptSource, firstFrameDecision: _decision, ...editor }) => editor));
}
export function originalProjectionCurrent(document: { script: string; shots: CreationShot[]; originalStoryboard?: OriginalStoryboardState }) {
  const state = document.originalStoryboard;
  let fingerprint: string | undefined;
  // Earlier drafts stored equivalent JSON without sorted object keys. JSON
  // storage/transports may reorder those keys while retaining the exact data.
  try {
    if(state){
      const previous:unknown=JSON.parse(state.editorFingerprint);
      if(!Array.isArray(previous)||previous.some(item=>!object(item)))return false;
      // Video direction is an independent accepted AI output, not a native
      // authoring edit. Older snapshots may have included these sidecar fields.
      fingerprint=canonical(previous.map(item=>{
        const {videoPrompt:_body,videoPromptSourceKey:_source,firstFrameDecision:_decision,...native}=item as Record<string,unknown>;return native;
      }));
    }
  } catch { return false; }
  return !!state && state.sourceScript === document.script && fingerprint === originalEditorFingerprint(document.shots)
    && state.shotIds.length === document.shots.length && state.shotIds.every((id, index) => id === document.shots[index]?.id);
}

/** Only the original packed record corresponding to this exact editor ID. */
export function originalShot(state: OriginalStoryboardState | undefined, shotId: string): LaomaRawShot | undefined {
  if (!state) return undefined;
  const index = state.shotIds.indexOf(shotId);
  return index < 0 ? undefined : (state.currentShots ?? state.packed.shots)[index];
}
