import type { CreationShot } from "./types";

/** Shared Xu checks the native fields below. Flat photography controls
 * are display-protected too; they are not reverse-converted into native raw shots.
 */
const nativeStructure=["timeline","sceneName","visual","dialogue","durationSeconds"] as const;
const displayStructure=[...nativeStructure,"shotSize","camera","cameraPosition","characters","characterLooks","startState","endState"] as const;
const own=(value:object,key:string)=>Object.prototype.hasOwnProperty.call(value,key);
export function flatShotEditConflict(shot:CreationShot,patch:Partial<CreationShot>):{code:"INVALID_EDIT"|"MANUAL_PROMPT_CONFLICT";message:string}|null {
  const structure=displayStructure.some(key=>own(patch,key)&&JSON.stringify(patch[key])!==JSON.stringify(shot[key]));
  if(!structure)return null;
  if(own(patch,"prompt"))return {code:"INVALID_EDIT",message:"请分别编辑完整提示词或结构字段，避免同时覆盖两份内容"};
  if(shot.promptOverride===true)return {code:"MANUAL_PROMPT_CONFLICT",message:"完整提示词已有手工修改，请先选择“恢复结构提示词”，再修改结构字段；手写内容尚未覆盖"};
  return null;
}
