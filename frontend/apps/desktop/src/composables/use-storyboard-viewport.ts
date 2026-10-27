import { computed, onBeforeUnmount, onMounted, ref, type Ref } from "vue";

/** Original main.js Uy/_y/gE (14406–14554). Geometry is device-only; zoom is intentionally session-only. */
export interface StoryboardPanelPreferences { left:number;right:number }
export const STORYBOARD_PANEL_KEY="vimix-storyboard-panels-v2";
export const DEFAULT_STORYBOARD_PANELS:StoryboardPanelPreferences={left:0.46,right:300};
export function normalizeStoryboardPanels(value:unknown):StoryboardPanelPreferences {
  if(!value||typeof value!=="object")return {...DEFAULT_STORYBOARD_PANELS};
  const v=value as Partial<StoryboardPanelPreferences>;
  return {left:typeof v.left==="number"&&Number.isFinite(v.left)?Math.max(0.15,Math.min(0.75,v.left)):0.46,
    right:typeof v.right==="number"&&Number.isFinite(v.right)?Math.max(200,Math.min(480,v.right)):300};
}
export function storyboardPanelLayout(width:number,preferences:StoryboardPanelPreferences,collapsed=false){
  const w=Math.max(64,Number.isFinite(width)?width:1200),available=w-16,leftMin=Math.min(380,available*0.38),centerMin=Math.min(260,available*0.27),
    rightMin=collapsed?Math.min(44,available*0.18):Math.min(250,available*0.28),rightMax=collapsed?rightMin:Math.min(480,available-leftMin-centerMin),
    right=Math.max(rightMin,Math.min(rightMax,collapsed?rightMin:preferences.right)),leftMax=available-right-centerMin,
    left=Math.max(leftMin,Math.min(leftMax,w*preferences.left)),center=available-left-right;
  return {left,right,center,leftMin,leftMax,rightMin,rightMax,columns:`${left}px 8px minmax(0,1fr) 8px ${right}px`};
}
export function nextStoryboardZoom(value:number,direction:-1|1){return direction<0?Math.max(0.55,Math.round((value-0.1)*10)/10):Math.min(1.25,Math.round((value+0.1)*10)/10);}

export function useStoryboardViewport(collapsed?:Ref<boolean>){
  const panels=ref<HTMLElement|null>(null),preferences=ref({...DEFAULT_STORYBOARD_PANELS}),width=ref(1200);
  const zoom=ref(typeof window!=="undefined"&&window.innerWidth<768?0.72:1);
  const layout=computed(()=>storyboardPanelLayout(width.value,preferences.value,collapsed?.value??false));
  let stopDrag=()=>{},observer:ResizeObserver|undefined;
  function measure(){const value=panels.value?.clientWidth;if(value&&Number.isFinite(value))width.value=value;}
  function save(value:StoryboardPanelPreferences){preferences.value=normalizeStoryboardPanels(value);try{localStorage.setItem(STORYBOARD_PANEL_KEY,JSON.stringify(preferences.value));}catch{/* Preserve the active geometry when device storage is unavailable. */}}
  function reset(){save({...DEFAULT_STORYBOARD_PANELS});}
  function start(event:PointerEvent,side:"left"|"right"){
    if(event.button!==0||side==="right"&&collapsed?.value)return;event.preventDefault();stopDrag();
    const element=panels.value;if(!element||element.clientWidth<=0)return;
    const scale=element.getBoundingClientRect().width/element.clientWidth;if(!Number.isFinite(scale)||scale<=0)return;
    const from=event.clientX,before={...preferences.value},bounds=layout.value,measured=width.value;let latest=before;
    const move=(next:PointerEvent)=>{const delta=(next.clientX-from)/scale;latest=side==="left"?{...before,left:Math.max(bounds.leftMin,Math.min(bounds.leftMax,bounds.left+delta))/measured}
      :{...before,right:Math.max(bounds.rightMin,Math.min(bounds.rightMax,bounds.right-delta))};preferences.value=latest;};
    const cursor=document.body.style.cursor,selection=document.body.style.userSelect;document.body.style.cursor="col-resize";document.body.style.userSelect="none";
    const stop=()=>{window.removeEventListener("pointermove",move);window.removeEventListener("pointerup",stop);window.removeEventListener("pointercancel",stop);window.removeEventListener("blur",stop);
      document.body.style.cursor=cursor;document.body.style.userSelect=selection;save(latest);stopDrag=()=>{};};
    window.addEventListener("pointermove",move);window.addEventListener("pointerup",stop);window.addEventListener("pointercancel",stop);window.addEventListener("blur",stop);stopDrag=stop;
  }
  function key(event:KeyboardEvent,side:"left"|"right"){
    if(!["ArrowLeft","ArrowRight","Home"].includes(event.key)||side==="right"&&collapsed?.value)return;event.preventDefault();
    if(event.key==="Home"){reset();return;}const delta=event.key==="ArrowRight"?16:-16,bounds=layout.value;
    save(side==="left"?{...preferences.value,left:Math.max(bounds.leftMin,Math.min(bounds.leftMax,bounds.left+delta))/width.value}
      :{...preferences.value,right:Math.max(bounds.rightMin,Math.min(bounds.rightMax,bounds.right-delta))});
  }
  onMounted(()=>{try{preferences.value=normalizeStoryboardPanels(JSON.parse(localStorage.getItem(STORYBOARD_PANEL_KEY)||"null"));}catch{/* The original default remains usable. */}
    measure();if(typeof ResizeObserver==="function"&&panels.value){observer=new ResizeObserver(measure);observer.observe(panels.value);}else window.addEventListener("resize",measure);});
  onBeforeUnmount(()=>{observer?.disconnect();window.removeEventListener("resize",measure);stopDrag();});
  return {panels,preferences,width,layout,zoom,start,key,reset,zoomIn:()=>{zoom.value=nextStoryboardZoom(zoom.value,1);},zoomOut:()=>{zoom.value=nextStoryboardZoom(zoom.value,-1);},resetZoom:()=>{zoom.value=1;}};
}
