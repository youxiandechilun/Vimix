import { resolveShotAssetDefinitions } from "./algorithms";
import { hasFinishedAssetImage } from "./asset-workflow";
import { videoSettings } from "./laoma-video-settings";
import type { StudioDocument } from "./studio-document";
import type { CreationAsset, CreationShot } from "./types";

const label=(asset:CreationAsset)=>`${asset.kind==="character"?asset.identityId?"人物造型":"人物":asset.kind==="scene"?"场景":"物品"}“${asset.name}”`;

/** The standard multi-reference flow must not silently drop an unfinished
 * setting image and fall back to text. Explicit first-frame/text modes retain
 * their own input contract; the caller checks this before starting new work. */
export function assertStudioVideoReferences(document:StudioDocument,shots:CreationShot[]):void {
  if(videoSettings(document.settings.video).referenceMode!=="all")return;
  const errors:string[]=[];
  for(const shot of shots){
    const references=resolveShotAssetDefinitions(shot,document.assets);
    if(!references.length){errors.push(`镜头 ${shot.order}“${shot.title}”尚未关联人物、场景或物品设定图`);continue;}
    const missing=references.filter(asset=>!hasFinishedAssetImage(asset));
    if(missing.length)errors.push(`镜头 ${shot.order}“${shot.title}”缺少成品图：${missing.map(label).join("、")}`);
  }
  if(errors.length)throw Error(`${errors.slice(0,3).join("；")}${errors.length>3?`；另有${errors.length-3}镜缺图`:""}。请先完成相应设定图，再生成视频提示词与视频`);
}
