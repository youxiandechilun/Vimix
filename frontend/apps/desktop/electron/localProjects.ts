import * as fs from "node:fs/promises";
import { createReadStream, createWriteStream } from "node:fs";
import { createHash, randomUUID } from "node:crypto";
import { Readable, Transform } from "node:stream";
import { pipeline } from "node:stream/promises";
import path from "node:path";

export interface LocalProjectSelection { shotId:string;imageCandidateId?:number;videoCandidateId?:number }
export interface LocalProjectSaveOptions { directory?:string|null;concurrency?:number;retryCount?:number;expectedRevision?:number;selectedMedia?:LocalProjectSelection[] }
export interface LocalProjectProgress { projectId:number;completed:number;total:number;resumed:boolean }
interface Resource { key:string;url:string;name:string;mimeType:string;size:number;sha256:string }
interface Snapshot { userId:number;projectId:number;revision:number;project:Record<string,unknown>;tasks:Record<string,unknown>[];resources:Resource[] }
export interface LocalProjectRevision { projectId:number;title:string;revision:string;shots:number }
export interface LocalProjectPending { projectId:number;title:string;createdAt:string }
export interface LocalProjectSaveResult { path:string;assets:number;shots:number;resumed:boolean;revision:string }
interface Configuration { apiBase:string;defaultDirectory:string;fetcher?:typeof fetch;onProgress?(progress:LocalProjectProgress,token:string):void;openPath?(file:string):Promise<string>;retryDelayMs?:number }
const revisionPattern=/^\d{4}-\d{2}-\d{2}T\d{2}-\d{2}-\d{2}-\d{3}Z-[0-9a-f]{8}$/;
const uuid=/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const maxMediaBytes=256*1024*1024;
const sha=(value:string)=>createHash("sha256").update(value).digest("hex");
const positive=(value:unknown):value is number=>typeof value==="number"&&Number.isSafeInteger(value)&&value>0;
const plain=(value:unknown):value is Record<string,unknown>=>!!value&&typeof value==="object"&&!Array.isArray(value);
async function directory(folder:string){await fs.mkdir(folder,{recursive:true});if((await fs.lstat(folder)).isSymbolicLink())throw Error("本地项目目录不能是链接");}
async function readJson(file:string):Promise<any>{const info=await fs.lstat(file);if(info.isSymbolicLink()||!info.isFile()||info.size>40_000_000)throw Error("本地记录无效");return JSON.parse(await fs.readFile(file,"utf8"));}
async function checkFolders(...folders:string[]){for(const folder of folders){const info=await fs.lstat(folder);if(info.isSymbolicLink()||!info.isDirectory())throw Error("本地项目不能引用外部链接");}}
async function snapshotFile(file:string,content:string){try{const info=await fs.lstat(file);if(info.isSymbolicLink()||!info.isFile())throw Error("本地记录不能引用外部链接");}catch(error){if((error as NodeJS.ErrnoException).code!=="ENOENT")throw error;}await fs.writeFile(file,content,{mode:0o600});}
async function fileMatches(file:string,record:{size:number;sha256:string}){try{const info=await fs.lstat(file);if(info.isSymbolicLink()||!info.isFile()||!info.size||info.size!==record.size)return false;const digest=createHash("sha256");for await(const bytes of createReadStream(file))digest.update(bytes);return digest.digest("hex")===record.sha256;}catch(error){if((error as NodeJS.ErrnoException).code==="ENOENT")return false;throw error;}}
const escaping=(value:unknown)=>String(value??"").replace(/[&<>"']/g,character=>({"&":"&amp;","<":"&lt;",">":"&gt;",'"':"&quot;","'":"&#39;"})[character]!);

/** Source-compatible directory snapshots: partial journals, bounded retry, verified reuse, offline HTML, and immutable versions. */
export function createLocalProjectStore(config:Configuration){
  const base=new URL(config.apiBase);if(!["http:","https:"].includes(base.protocol)||base.username||base.password||base.search||base.hash)throw Error("后端地址无效");
  const fetcher=config.fetcher??fetch,writes=new Map<string,Promise<unknown>>(),accounts=new Map<string,number>();
  function endpoint(route:string){return new URL(base.pathname.replace(/\/$/,"")+route,base.origin);}
  function auth(token:string){if(typeof token!=="string"||!token||token.length>8192||/[\s\x00-\x1f\x7f]/.test(token))throw Error("请先登录");return {Authorization:`Bearer ${token}`};}
  async function request(route:string,token:string,body?:unknown){
    const url=endpoint(route);const response=await fetcher(url,{method:body===undefined?"GET":"POST",headers:{...auth(token),...(body===undefined?{}:{"Content-Type":"application/json"})},...(body===undefined?{}:{body:JSON.stringify(body)}),redirect:"error",signal:AbortSignal.timeout(20000)});
    if(!response.ok)throw Error(`本地项目读取失败（HTTP ${response.status}）`);const result=await response.json();
    if(!plain(result)||result.code!=="OK"||result.data===undefined)throw Error("项目响应无效");return result.data;
  }
  async function scope(token:string,chosen?:string|null){auth(token);let userId=accounts.get(token);if(!userId){const profile=await request("/api/v1/me",token);if(!plain(profile)||!positive(profile.id))throw Error("请先登录");userId=profile.id;accounts.set(token,userId);if(accounts.size>8)accounts.delete(accounts.keys().next().value!);}
    const root=chosen?.trim()||config.defaultDirectory;if(!path.isAbsolute(root)||root.includes("\0"))throw Error("请选择有效项目文件夹");
    return {userId,root:path.join(path.resolve(root),sha(String(userId)).slice(0,32))};
  }
  function checkedProject(id:number){if(!positive(id))throw Error("项目编号无效");return String(id);}
  async function media(resource:Resource,revision:string,token:string,retryCount:number){
    if(!resource||typeof resource.key!=="string"||!(/^(?:asset|candidate):[1-9]\d*$/).test(resource.key)||!/^[-a-zA-Z0-9._]+$/.test(resource.name)||!/^image\/(?:png|jpeg|webp|gif|avif)$|^video\/(?:mp4|webm)$/.test(resource.mimeType)
      ||!Number.isSafeInteger(resource.size)||resource.size<1||resource.size>maxMediaBytes||!(/^[0-9a-f]{64}$/).test(resource.sha256))throw Error("素材元数据无效或超过256MiB");
    const url=new URL(resource.url,base);const prefix=base.pathname.replace(/\/$/,"")+"/api/v1/public/files/";
    if(url.origin!==base.origin||!url.pathname.startsWith(prefix)||!/^\d+$/.test(url.pathname.slice(prefix.length))||url.username||url.password||url.hash)throw Error("素材地址不属于当前后端");
    const name=sha(resource.key).slice(0,16)+"-"+resource.name,file=path.join(revision,"media",name),journal=file+".json";
    for(const item of await fs.readdir(path.dirname(file),{withFileTypes:true})){if(item.name.startsWith(name+".")&&item.name.endsWith(".part")&&uuid.test(item.name.slice(name.length+1,-5))){if(item.isSymbolicLink()||!item.isFile())throw Error("本地下载记录无效");await fs.unlink(path.join(path.dirname(file),item.name));}}
    try{const record=await readJson(journal);if(record.key===resource.key&&record.sha256===resource.sha256&&await fileMatches(file,record))return {file,name};}catch(error){if((error as NodeJS.ErrnoException).code!=="ENOENT"&&!(error instanceof SyntaxError))throw error;}
    for(const own of [file,journal])try{if((await fs.lstat(own)).isSymbolicLink())throw Error("本地素材不能是链接");await fs.unlink(own);}catch(error){if((error as NodeJS.ErrnoException).code!=="ENOENT")throw error;}
    for(let attempt=0;attempt<=retryCount;attempt++){
      const part=file+"."+randomUUID()+".part";let retryable=false;
      try{
        let response:Response;try{response=await fetcher(url,{headers:auth(token),redirect:"error",signal:AbortSignal.timeout(180000)});}catch(error){retryable=true;throw error;}
        if(!response.ok||!response.body){retryable=[408,429,500,502,503,504].includes(response.status);throw Error("下载响应无效");}
        const mime=response.headers.get("content-type")?.split(";",1)[0]?.trim().toLowerCase();if(mime!==resource.mimeType)throw Error("素材类型不正确");
        const length=response.headers.get("content-length"),expected=length===null?null:Number(length);
        if(expected!==null&&(!Number.isSafeInteger(expected)||expected<=0||expected>maxMediaBytes))throw Error("素材大小超出限制");
        let size=0;const digest=createHash("sha256"),verify=new Transform({transform(chunk,_encoding,done){size+=chunk.length;if(size>maxMediaBytes){done(Error("素材大小超出限制"));return;}digest.update(chunk);done(null,chunk);}});
        try{await pipeline(Readable.fromWeb(response.body as Parameters<typeof Readable.fromWeb>[0]),verify,createWriteStream(part,{flags:"wx",mode:0o600}));}
        catch(error){retryable=!["ENOSPC","EACCES","EPERM"].includes((error as NodeJS.ErrnoException).code??"")&&size<=maxMediaBytes;throw error;}
        const digestValue=digest.digest("hex");if(!size||size!==resource.size||expected!==null&&size!==expected||digestValue!==resource.sha256){retryable=true;throw Error("素材尚未下载完整");}
        await fs.rename(part,file);await fs.writeFile(journal,JSON.stringify({key:resource.key,url:resource.url,size,sha256:digestValue}),{flag:"wx",mode:0o600});return {file,name};
      }catch{if(!retryable||attempt===retryCount)throw Error(`素材下载失败：${name}，已保留完整素材，可稍后继续保存`);await new Promise(resolve=>setTimeout(resolve,(config.retryDelayMs??750)*(attempt+1)));}
      finally{await fs.rm(part,{force:true});}
    }
    throw Error("素材下载未完成");
  }
  async function save(projectId:number,token:string,options:LocalProjectSaveOptions={}){
    checkedProject(projectId);const account=await scope(token,options.directory),key=account.root+":"+projectId;
    if(writes.has(key))return writes.get(key) as Promise<LocalProjectSaveResult>;
    const saving=(async()=>{
      const concurrency=options.concurrency??3,retryCount=options.retryCount??2;
      if(!Number.isInteger(concurrency)||concurrency<1||concurrency>6||!Number.isInteger(retryCount)||retryCount<0||retryCount>5)throw Error("下载设置无效");
      const manifest=await request(`/api/v1/projects/${projectId}/studio/local-snapshot`,token,{expectedRevision:options.expectedRevision,selectedMedia:options.selectedMedia??[]}) as Snapshot;
      if(manifest.userId!==account.userId||manifest.projectId!==projectId||!plain(manifest.project)||manifest.project.id!==projectId||!Array.isArray(manifest.project.storyboards)||!Array.isArray(manifest.tasks)||!Array.isArray(manifest.resources)||manifest.resources.length>3000
        ||new Set(manifest.resources.map(resource=>resource?.key)).size!==manifest.resources.length)throw Error("项目响应无效");
      await directory(account.root);const folder=path.join(account.root,String(projectId));await directory(folder);
      const fingerprint=sha(JSON.stringify({project:manifest.project,tasks:manifest.tasks.map(task=>({id:task.id,status:task.status})),downloads:manifest.resources.map(resource=>[resource.key,resource.sha256])}));
      let revision=new Date().toISOString().replace(/[:.]/g,"-")+"-"+randomUUID().slice(0,8),resumed=false;
      for(const item of (await fs.readdir(folder,{withFileTypes:true})).sort((a,b)=>b.name.localeCompare(a.name))){if(!item.isDirectory()||item.isSymbolicLink()||!item.name.startsWith(".partial-")||!revisionPattern.test(item.name.slice(9)))continue;
        try{const pending=await readJson(path.join(folder,item.name,"pending.json"));if(pending.version===1&&pending.projectId===projectId&&pending.fingerprint===fingerprint){revision=item.name.slice(9);resumed=true;break;}}catch{/* Preserve corrupt or obsolete saves. */}}
      const partial=path.join(folder,".partial-"+revision);await directory(partial);await directory(path.join(partial,"media"));
      if(!resumed)await fs.writeFile(path.join(partial,"pending.json"),JSON.stringify({version:1,projectId,title:manifest.project.title,fingerprint,createdAt:new Date().toISOString()}),{flag:"wx",mode:0o600});
      const mediaIndex:Record<string,string>={};let cursor=0,completed=0,failure:unknown=null;
      config.onProgress?.({projectId,completed:0,total:manifest.resources.length,resumed},token);
      await Promise.all(Array.from({length:Math.min(concurrency,manifest.resources.length)},async()=>{while(!failure&&cursor<manifest.resources.length){const resource=manifest.resources[cursor++]!;try{const saved=await media(resource,partial,token,retryCount);mediaIndex[resource.key]="media/"+saved.name;completed++;config.onProgress?.({projectId,completed,total:manifest.resources.length,resumed},token);}catch(error){failure=error;}}}));
      if(failure)throw failure;
      await snapshotFile(path.join(partial,"project.json"),JSON.stringify(manifest.project,null,2));await snapshotFile(path.join(partial,"tasks.json"),JSON.stringify(manifest.tasks,null,2));await snapshotFile(path.join(partial,"media-index.json"),JSON.stringify(mediaIndex,null,2));
      await snapshotFile(path.join(partial,"查看项目.html"),offlineHtml(manifest.project,manifest.tasks,mediaIndex));
      await snapshotFile(path.join(partial,"complete.json"),JSON.stringify({version:1,projectId,createdAt:new Date().toISOString(),assets:manifest.resources.length,shots:manifest.project.storyboards.length}));
      const complete=path.join(folder,revision);await fs.rename(partial,complete);return {path:complete,assets:manifest.resources.length,shots:manifest.project.storyboards.length,resumed,revision};
    })();writes.set(key,saving);try{return await saving;}finally{if(writes.get(key)===saving)writes.delete(key);}
  }
  async function completedFile(root:string,projectId:number,revision:string){checkedProject(projectId);if(!revisionPattern.test(revision))throw Error("本地项目版本无效");
    const folder=path.join(root,String(projectId)),target=path.join(folder,revision);
    for(const item of [root,folder,target,path.join(target,"complete.json"),path.join(target,"查看项目.html")])if((await fs.lstat(item)).isSymbolicLink())throw Error("本地项目不能引用外部链接");
    const complete=await readJson(path.join(target,"complete.json"));if(complete.version!==1||complete.projectId!==projectId)throw Error("本地项目尚未保存完整");return path.join(target,"查看项目.html");
  }
  async function snapshots(token:string,chosen?:string|null):Promise<LocalProjectRevision[]>{const account=await scope(token,chosen),result:LocalProjectRevision[]=[];
    try{await checkFolders(account.root);}catch(error){if((error as NodeJS.ErrnoException).code==="ENOENT")return [];throw error;}
    for(const project of await fs.readdir(account.root,{withFileTypes:true}).catch(error=>{if(error.code==="ENOENT")return [];throw error;})){if(!project.isDirectory()||project.isSymbolicLink()||!/^\d+$/.test(project.name)||!positive(Number(project.name)))continue;
      for(const revision of await fs.readdir(path.join(account.root,project.name),{withFileTypes:true})){if(!revision.isDirectory()||revision.isSymbolicLink()||!revisionPattern.test(revision.name))continue;
        try{await completedFile(account.root,Number(project.name),revision.name);const item=await readJson(path.join(account.root,project.name,revision.name,"project.json"));if(item.id===Number(project.name)&&Array.isArray(item.storyboards))result.push({projectId:item.id,title:String(item.title??"未命名项目"),revision:revision.name,shots:item.storyboards.length});}catch{/* Incomplete saves never appear as completed. */}}}
    return result.sort((a,b)=>b.revision.localeCompare(a.revision));
  }
  async function pending(token:string,chosen?:string|null):Promise<LocalProjectPending[]>{const account=await scope(token,chosen),result:LocalProjectPending[]=[];
    try{await checkFolders(account.root);}catch(error){if((error as NodeJS.ErrnoException).code==="ENOENT")return [];throw error;}
    for(const project of await fs.readdir(account.root,{withFileTypes:true}).catch(error=>{if(error.code==="ENOENT")return [];throw error;})){if(!project.isDirectory()||project.isSymbolicLink()||!/^\d+$/.test(project.name))continue;
      for(const revision of await fs.readdir(path.join(account.root,project.name),{withFileTypes:true})){if(!revision.isDirectory()||revision.isSymbolicLink()||!revision.name.startsWith(".partial-")||!revisionPattern.test(revision.name.slice(9)))continue;
        try{const item=await readJson(path.join(account.root,project.name,revision.name,"pending.json"));if(item.version===1&&item.projectId===Number(project.name)&&typeof item.createdAt==="string")result.push({projectId:item.projectId,title:String(item.title??"未命名项目"),createdAt:item.createdAt});}catch{/* Preserve damaged journals. */}}}
    return result.sort((a,b)=>b.createdAt.localeCompare(a.createdAt)).filter((item,index,all)=>all.findIndex(other=>other.projectId===item.projectId)===index);
  }
  async function open(projectId:number,revision:string,token:string,chosen?:string|null){const account=await scope(token,chosen),file=await completedFile(account.root,projectId,revision);if(!config.openPath)return {path:file};const error=await config.openPath(file);if(error)throw Error("无法打开本地作品");return {path:file};}
  async function openDirectory(token:string,chosen?:string|null){const account=await scope(token,chosen),folder=path.dirname(account.root);await directory(folder);if(config.openPath&&await config.openPath(folder))throw Error("无法打开项目文件夹");return {path:folder};}
  function documentFile(root:string,id:number){return path.join(root,checkedProject(id),"autosave","draft.json");}
  async function readDraftFile(root:string,id:number){try{const file=documentFile(root,id);await checkFolders(root,path.dirname(path.dirname(file)),path.dirname(file));const item=await readJson(file);if(item.version!==1||!plain(item.project)||item.project.id!==id||typeof item.project.title!=="string"||!plain(item.project.document)||typeof item.savedAt!=="string")throw Error();return item;}catch(error){if((error as NodeJS.ErrnoException).code==="ENOENT")return null;throw Error("本地草稿无法读取，请保留原文件");}}
  function serialize(key:string,operation:()=>Promise<unknown>){const before=writes.get(key),next=(before??Promise.resolve()).catch(()=>{}).then(operation);writes.set(key,next);void next.finally(()=>{if(writes.get(key)===next)writes.delete(key);}).catch(()=>{});return next;}
  async function saveDraft(projectId:number,title:string,document:unknown,token:string,chosen?:string|null){const account=await scope(token,chosen),file=documentFile(account.root,projectId);
    const item={version:1,savedAt:new Date().toISOString(),project:{id:projectId,title,document}},raw=JSON.stringify(item);if(typeof title!=="string"||title.length>100||!plain(document)||Buffer.byteLength(raw)>5*1024*1024)throw Error("项目草稿格式不正确或内容过大");
    return serialize(file,async()=>{const folder=path.dirname(file);await directory(account.root);await directory(path.dirname(folder));await directory(folder);const previous=await readDraftFile(account.root,projectId);if(previous)await atomic(file+".previous",JSON.stringify(previous));await atomic(file,raw);return {savedAt:item.savedAt};});}
  async function readDraft(projectId:number,token:string,chosen?:string|null){const account=await scope(token,chosen),file=documentFile(account.root,projectId);await writes.get(file)?.catch(()=>{});return readDraftFile(account.root,projectId);}
  function checkpointFile(root:string,id:number,episodeId:string|null){if(episodeId!==null&&!uuid.test(episodeId))throw Error("剧集编号无效");return path.join(path.dirname(documentFile(root,id)),`inference-${episodeId??"full"}.json`);}
  function validateCheckpoint(raw:string|null,id:number,episodeId:string|null){if(raw===null)return;if(typeof raw!=="string"||raw.length>12_000_000)throw Error("分镜恢复记录过大或格式无效");let data,input;try{data=JSON.parse(raw);input=JSON.parse(data.inputSignature);}catch{throw Error("分镜恢复记录格式无效");}
    if(data.version!==1||(input.projectId!==id&&input.projectId!==String(id))||(input.episodeId??null)!==episodeId||!Array.isArray(data.chunks)||!Array.isArray(data.results)||!Array.isArray(data.cache)||typeof data.shotsSignature!=="string")throw Error("分镜恢复记录不属于当前项目或剧集");}
  async function checkpointRecord(root:string,id:number,episodeId:string|null){const file=checkpointFile(root,id,episodeId);try{await checkFolders(root,path.dirname(path.dirname(file)),path.dirname(file));const record=await readJson(file);if(record.version!==1||record.projectId!==id||record.episodeId!==episodeId)throw Error();validateCheckpoint(record.checkpoint,id,episodeId);return record;}catch(error){if((error as NodeJS.ErrnoException).code==="ENOENT")return null;throw Error("本地分镜恢复记录无法读取，请保留原文件");}}
  async function saveCheckpoint(projectId:number,episodeId:string|null,raw:string|null,token:string,chosen?:string|null){if(raw==="null")raw=null;const account=await scope(token,chosen),file=checkpointFile(account.root,projectId,episodeId);validateCheckpoint(raw,projectId,episodeId);
    const record={version:1,projectId,episodeId,savedAt:new Date().toISOString(),checkpoint:raw};if(Buffer.byteLength(JSON.stringify(record))>40_000_000)throw Error("分镜恢复记录过大");
    return serialize(file,async()=>{const folder=path.dirname(file);await directory(account.root);await directory(path.dirname(folder));await directory(folder);const previous=await checkpointRecord(account.root,projectId,episodeId);
      if(previous?.checkpoint){const priorTask=JSON.parse(previous.checkpoint).singleRequestKey,nextTask=raw===null?null:JSON.parse(raw).singleRequestKey;if(priorTask&&priorTask!==nextTask)await fs.writeFile(file+".archive-"+Date.now()+"-"+randomUUID()+".json",JSON.stringify(previous),{flag:"wx",mode:0o600});}
      if(previous)await atomic(file+".previous",JSON.stringify(previous));await atomic(file,JSON.stringify(record));});}
  async function readCheckpoint(projectId:number,episodeId:string|null,token:string,chosen?:string|null){const account=await scope(token,chosen),file=checkpointFile(account.root,projectId,episodeId);await writes.get(file)?.catch(()=>{});const record=await checkpointRecord(account.root,projectId,episodeId);return record?record.checkpoint??"null":null;}
  return {save,snapshots,pending,open,openDirectory,saveDraft,readDraft,saveCheckpoint,readCheckpoint,hasPending:()=>writes.size>0,waitForWrites:async()=>{while(writes.size)await Promise.all([...writes.values()]);},defaultDirectory:config.defaultDirectory};
}
async function atomic(file:string,raw:string){try{const existing=await fs.lstat(file);if(existing.isSymbolicLink()||!existing.isFile())throw Error("本地记录不能引用外部链接");}catch(error){if((error as NodeJS.ErrnoException).code!=="ENOENT")throw error;}
  const temporary=file+"."+randomUUID()+".tmp";try{await fs.writeFile(temporary,raw,{flag:"wx",mode:0o600});await fs.rename(temporary,file);}finally{await fs.rm(temporary,{force:true});}}
function offlineHtml(project:Record<string,unknown>,tasks:Record<string,unknown>[],media:Record<string,string>){
  const rows=Array.isArray(project.storyboards)?project.storyboards as Record<string,unknown>[]:[];
  const cards=rows.map((shot,index)=>{const task=tasks.find(task=>String(task.id)===String(shot.videoTaskId)),video=task?media[String(task.resultUrl)]:null;return `<article><h2>${index+1}. ${escaping(shot.title)}</h2><p>${escaping(shot.durationSeconds)} 秒</p>${video?`<video controls preload="metadata" src="${video}"></video>`:""}<pre>${escaping(shot.prompt||shot.visual)}</pre></article>`;}).join("");
  const groups=[["人物",project.characters],["场景",project.scenes],["道具",project.props]].map(([label,items])=>`<section><h2>${label}</h2><div class="assets">${(Array.isArray(items)?items as Record<string,unknown>[]:[]).map(item=>`<article><h3>${escaping(item.name)}</h3>${media[String(item.imageUrl)]?`<a href="${media[String(item.imageUrl)]}"><img loading="lazy" src="${media[String(item.imageUrl)]}" alt="${escaping(item.name)}"></a>`:""}<pre>${escaping(item.description)}</pre></article>`).join("")}</div></section>`).join("");
  return `<!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src 'self'; media-src 'self'; style-src 'unsafe-inline'"><title>${escaping(project.title)}</title><style>body{background:#151619;color:#dedee2;font:16px system-ui;max-width:1100px;margin:40px auto;padding:0 24px}article{border:1px solid #393a41;border-radius:8px;padding:24px;margin:20px 0}pre{white-space:pre-wrap;overflow-wrap:anywhere;line-height:1.8}video,img{max-width:100%;max-height:480px}.assets{display:grid;grid-template-columns:repeat(auto-fit,minmax(240px,1fr));gap:16px}.assets article{margin:0}summary{cursor:pointer;padding:16px 0}h1{font-size:28px}</style><h1>${escaping(project.title)}</h1><p>本地项目快照 · 可离线查看，继续生成需联网。</p><details><summary>查看原始剧本</summary><pre>${escaping(project.scriptText)}</pre></details>${groups}<h2>分镜与视频</h2>${cards}</html>`;
}
