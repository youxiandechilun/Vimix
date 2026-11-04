import { resolveShotAssetDefinitions } from "./algorithms";
import { videoSettings } from "./laoma-video-settings";
import type { StudioDocument } from "./studio-document";
import type { CreationAsset, CreationShot } from "./types";

const canonical=(value:unknown):string=>JSON.stringify(value,(_key,item:unknown)=>item&&typeof item==="object"&&!Array.isArray(item)
  ?Object.fromEntries(Object.entries(item).sort(([a],[b])=>a.localeCompare(b))):item);

/** cyrb53: a compact UI freshness fingerprint, not cryptographic authorization. */
function fingerprint(text:string):string {
  let a=0xdeadbeef,b=0x41c6ce57;
  for(let i=0;i<text.length;i++){const code=text.charCodeAt(i);a=Math.imul(a^code,2654435761);b=Math.imul(b^code,1597334677);}
  a=Math.imul(a^(a>>>16),2246822507)^Math.imul(b^(b>>>13),3266489909);
  b=Math.imul(b^(b>>>16),2246822507)^Math.imul(a^(a>>>13),3266489909);
  return (4294967296*(b&2097151)+(a>>>0)).toString(36);
}
const assetSource=({id,kind,name,description,identityId,lookStage,lookEvidence,voiceDescription,assetId,mainReferenceAssetId,referenceAssetIds}:CreationAsset)=>
  ({id,kind,name,description,identityId,lookStage,lookEvidence,voiceDescription,assetId,mainReferenceAssetId,referenceAssetIds});
function authoring(shot:CreationShot){
  const {id,title,order,prompt,promptOverride,videoPrompt,videoPromptSourceKey,firstFrameDecision,imageUrl,videoUrl,imageAssetId,videoAssetId,imageCandidateId,videoCandidateId,
    firstFrameAssetId,firstFrameUrl,firstFrameSignature,firstFrameSignatureVersion,firstFrameSource,firstFrameSourceCandidateId,...source}=shot;
  return source;
}

/** The existing script/coverage guards protect the full source. Only the exact
 * current-shot source quotes belong here, avoiding one full script per shot. */
export function videoPromptSourceKey(document:StudioDocument,shot:CreationShot):string {
  const matched=resolveShotAssetDefinitions(shot,document.assets),assets=new Map(matched.map(asset=>[asset.id,asset]));
  for(const asset of matched){let parent=asset.identityId;const seen=new Set<string>();while(parent&&!seen.has(parent)){
    seen.add(parent);const identity=document.assets.find(item=>item.id===parent);if(!identity)break;assets.set(identity.id,identity);parent=identity.identityId;
  }}
  const index=document.shots.findIndex(item=>item.id===shot.id),previous=shot.transition==="continue"&&index>0?document.shots[index-1]:undefined;
  const sourceQuotes=shot.timeline.map(piece=>{const beat=document.beats.find(item=>item.id===piece.sourceBeatId);return{
    beatId:piece.sourceBeatId,start:piece.sourceStart,end:piece.sourceEnd,kind:beat?.kind,speaker:beat?.speaker,
    text:beat?.text.slice(piece.sourceStart,piece.sourceEnd)
  };});
  return `svps1:${fingerprint(canonical({shot:authoring(shot),sourceQuotes,style:document.settings.visualStyle,ratio:document.settings.aspectRatio,
    ...(shot.firstFrameDecision ? { frameMode: shot.firstFrameDecision.mode, referenceMode: videoSettings(document.settings.video).referenceMode } : {}),
    assets:[...assets.values()].sort((a,b)=>a.id.localeCompare(b.id)).map(assetSource),
    previous:previous?{sceneName:previous.sceneName,episodeId:previous.episodeId,characters:previous.characters,characterLooks:previous.characterLooks,
      ...(shot.firstFrameDecision ? { cameraPosition: previous.cameraPosition, shotSize: previous.shotSize, visual: previous.visual } : {}),
      endState:previous.endState,tail:previous.timeline.at(-1)}:null}))}`;
}

export function studioVideoPromptIsCurrent(document:StudioDocument,shot:CreationShot):boolean {
  if(typeof shot.videoPrompt!=="string"||!shot.videoPrompt.trim()||shot.videoPrompt.length>16000||!shot.videoPromptSourceKey)return false;
  try{return shot.videoPromptSourceKey===videoPromptSourceKey(document,shot);}catch{return false;}
}

/** Call only for rows authored by this accepted AI result, with the final
 * document/shot order. Local edits retain old text and keys instead of rebinding. */
export function bindStudioVideoPrompts(document:StudioDocument,shots:CreationShot[]):CreationShot[] {
  return shots.map(shot=>{
    if(shot.videoPrompt===undefined)return shot;
    if(typeof shot.videoPrompt!=="string"||!shot.videoPrompt.trim()||shot.videoPrompt.length>16000)throw Error("AI分镜视频提示词须为1至16000字符，原文未截断");
    return {...shot,videoPromptSourceKey:videoPromptSourceKey(document,shot)};
  });
}
