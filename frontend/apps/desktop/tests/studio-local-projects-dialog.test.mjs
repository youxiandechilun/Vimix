import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { markRaw, ref } from "vue";
import { componentServer, mountComponent, click, textOf, settle } from "./helpers/component-host.mjs";
const server=await componentServer(resolve(import.meta.dirname,".."),{hoistStatic:false});after(()=>server.close());
const Dialog=(await server.ssrLoadModule("/src/components/studio/StudioLocalProjectsDialog.vue")).default;
function controller(){const calls=[];return markRaw({supported:ref(true),saving:ref(false),refreshing:ref(false),progress:ref(null),error:ref(""),directory:ref("E:\\项目"),concurrency:ref(3),retryCount:ref(2),snapshots:ref([{projectId:4,title:"项目甲",revision:"2026-10-27T12-00-00-000Z-1234abcd",shots:2}]),pending:ref([{projectId:5,title:"待完成项目",createdAt:"2026-10-27T12:00:00Z"}]),draftRecovery:ref(null),calls,
  refresh:async()=>calls.push("refresh"),chooseDirectory:async()=>calls.push("choose"),openDirectory:async()=>calls.push("directory"),saveLocal:async id=>calls.push(["save",id]),openSnapshot:async revision=>calls.push(["open",revision.projectId]),resolveDraftRecovery:async apply=>{calls.push(["restore",apply]);return apply?{schemaVersion:1,script:"恢复原文"}:null;}});}
const button=(view,label)=>view.nodes().find(node=>node.tag==="button"&&textOf(node).trim()===label);
test("本地作品提供继续保存、保存详情、打开，设置页支持目录和原并发重试范围",async context=>{
  const local=controller(),view=await mountComponent(context,Dialog,{open:true,initialPane:"projects",controller:local});assert.equal(local.calls[0],"refresh");
  await click(button(view,"继续保存"));assert.deepEqual(local.calls.at(-1),["save",5]);await click(button(view,"打开作品"));assert.deepEqual(local.calls.at(-1),["open",4]);assert.ok(view.nodes().some(node=>node.tag==="summary"&&textOf(node)==="保存详情"));
  await click(button(view,"保存设置"));await settle();assert.ok(view.nodes().some(node=>node.props["aria-label"]==="项目保存位置"));await click(button(view,"选择文件夹"));assert.equal(local.calls.at(-1),"choose");
  const concurrency=view.nodes().find(node=>node.props["aria-label"]==="同时下载数量"),retry=view.nodes().find(node=>node.props["aria-label"]==="失败重试次数");assert.deepEqual(concurrency.options.map(option=>option.props.value),[1,2,3,4,5,6]);assert.deepEqual(retry.options.map(option=>option.props.value),[0,1,2,3,4,5]);
});
test("未同步草稿使用独立居中Modal；确认后发出恢复文档，不展示行内确认条",async context=>{
  const local=controller();local.draftRecovery.value={projectId:4,title:"项目甲",savedAt:"2026-10-27T12:00:00Z",document:{schemaVersion:1,script:"恢复原文"}};const restored=[];
  const view=await mountComponent(context,Dialog,{open:true,controller:local,onRestoreDocument:document=>restored.push(document)});
  const dialogs=view.nodes().filter(node=>node.props.role==="dialog");assert.equal(dialogs.length,1);assert.equal(dialogs[0].props["aria-label"],"发现本机未同步草稿");assert.equal(button(view,"打开作品"),undefined);
  await click(button(view,"恢复本机草稿"));await settle();assert.deepEqual(local.calls.at(-1),["restore",true]);assert.equal(restored[0].script,"恢复原文");
});
