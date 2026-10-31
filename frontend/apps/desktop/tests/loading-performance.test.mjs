import assert from "node:assert/strict";
import { after,test } from "node:test";
import { resolve } from "node:path";
import { ref,nextTick } from "vue";
import { componentServer,mountComponent,settle } from "./helpers/component-host.mjs";
import { mountComposableHost } from "./helpers/composable-host.mjs";
const server=await componentServer(resolve(import.meta.dirname,".."),{hoistStatic:false});after(()=>server.close());
const {warmRouteComponent}=await server.ssrLoadModule("/src/composables/useRoutePrefetch.ts");
const {useSyncPolling}=await server.ssrLoadModule("/src/composables/useSyncPolling.ts");
const {useReturnRefresh}=await server.ssrLoadModule("/src/composables/useReturnRefresh.ts");
const Preview=(await server.ssrLoadModule("/src/components/common/LazyVideoThumbnail.vue")).default;
const deferred=()=>{let resolve,reject;const promise=new Promise((yes,no)=>{resolve=yes;reject=no;});return{promise,resolve,reject};};
const delay=ms=>new Promise(resolve=>setTimeout(resolve,ms));
test("同一页面的重复预加载共享一次读取，失败不会污染正式导航或永久缓存",async()=>{
 let calls=0;const gate=deferred(),loader=()=>{calls++;return gate.promise;};
 const a=warmRouteComponent(loader),b=warmRouteComponent(loader);await Promise.resolve();assert.equal(calls,1);
 gate.resolve({});await Promise.all([a,b]);await warmRouteComponent(loader);assert.equal(calls,1);
 let failures=0;const failed=()=>{failures++;throw Error("离线");};
 await warmRouteComponent(failed);await warmRouteComponent(failed);assert.equal(failures,2);
});
test("视频缩略图只有靠近视口才绑定真实地址，切源和卸载丢弃旧观察回调",async context=>{
 const previous=Object.getOwnPropertyDescriptor(globalThis,"IntersectionObserver"),observers=[];
 Object.defineProperty(globalThis,"IntersectionObserver",{configurable:true,value:class{
 constructor(callback,options){this.callback=callback;this.options=options;observers.push(this);}observe(target){this.target=target;}disconnect(){this.disconnected=true;}
 }});
 context.after(()=>{if(previous)Object.defineProperty(globalThis,"IntersectionObserver",previous);else delete globalThis.IntersectionObserver;});
 const host=await mountComponent(context,Preview,{src:"/first.mp4"});
 const video=()=>host.nodes().find(n=>n.tag==="video");
 assert.equal(video().props.src,undefined);assert.equal(observers[0].options.rootMargin,"250px 0px");
 observers[0].callback([{isIntersecting:true}]);await settle();assert.equal(video().props.src,"/first.mp4");assert.equal(observers[0].disconnected,true);
 host.props.value={src:"/second.mp4"};await settle();
 assert.equal(video().props.src,undefined);observers[0].callback([{isIntersecting:true}]);await settle();assert.equal(video().props.src,undefined);
 observers[1].callback([{isIntersecting:true}]);await settle();assert.equal(video().props.src,"/second.mp4");
});
test("不支持视口观察器时仍显示可用视频缩略图",async context=>{
 const host=await mountComponent(context,Preview,{src:"/fallback.mp4"});
 assert.equal(host.nodes().find(n=>n.tag==="video").props.src,"/fallback.mp4");
});
test("同步状态在慢刷新中改变也不并发查询，停用缓存页面后不排后续任务",async context=>{
 const native=setTimeout;context.mock.method(globalThis,"setTimeout",(fn,ms,...args)=>native(fn,ms===2000?5:ms,...args));
 const pending=ref(true),first=deferred();let calls=0;
 const host=mountComposableHost(context,()=>useSyncPolling(()=>pending.value,async()=>{calls++;if(calls===1)await first.promise;}),true);
 await delay(12);assert.equal(calls,1);pending.value=false;await nextTick();await delay(18);assert.equal(calls,1);
 await host.deactivate();first.resolve();await delay(15);assert.equal(calls,1);
});
test("缓存页面返回时的同步异常被控制，不使页面激活过程失败",async context=>{
 let calls=0;
 const host=mountComposableHost(context,()=>useReturnRefresh(()=>{calls++;throw Error("暂时不可用");}),true);
 await host.deactivate();await host.activate();await Promise.resolve();assert.equal(calls,1);
});
