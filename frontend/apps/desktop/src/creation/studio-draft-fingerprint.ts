import { readStudio, type StudioDocument } from "./studio-document";

const positive=(value:unknown)=>typeof value==="number"&&Number.isSafeInteger(value)&&value>0;
function canonical(value:unknown):unknown {
  if(Array.isArray(value))return value.map(canonical);
  if(value&&typeof value==="object")return Object.fromEntries(Object.entries(value).sort(([a],[b])=>a.localeCompare(b)).map(([key,item])=>[key,canonical(item)]));
  return value;
}
/** Preview addresses expire; the stable media selection and all authoring remain meaningful. */
export function studioDraftFingerprint(title:string,document:StudioDocument):string {
  const copy=readStudio(document);
  for(const asset of copy.assets){
    if(positive(asset.assetId)||positive(asset.imageCandidateId))delete asset.imageUrl;
    if(positive(asset.mainReferenceAssetId))delete asset.mainReferenceImageUrl;
    if(asset.referenceAssetIds?.length){
      const ids=asset.referenceAssetIds,urls=asset.referenceImages??[];
      // Keep any address without an owned reference ID, including legacy URL-only references.
      asset.referenceImages=Array.from({length:Math.max(ids.length,urls.length)},(_,index)=>positive(ids[index])?"":urls[index]??"");
    }
  }
  for(const shot of [...copy.shots,...(copy.storyboardBackup?.shots??[])]){
    if(positive(shot.imageAssetId)||positive(shot.imageCandidateId)||positive(shot.firstFrameAssetId))delete shot.imageUrl;
    if(positive(shot.videoAssetId)||positive(shot.videoCandidateId))delete shot.videoUrl;
    if(positive(shot.firstFrameAssetId))delete shot.firstFrameUrl;
  }
  return JSON.stringify(canonical({title,document:copy}));
}
