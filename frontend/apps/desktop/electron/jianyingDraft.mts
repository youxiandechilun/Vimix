/** Original shipped Jianying 5.9 draft generator, ported with parameter types only.
 * The caller must supply verified local video files and measured media metadata.
 * Evidence and source bytes: jianyingDraft.manifest.json. */
export interface JianyingClip { name: string; path: string; seconds: number; width?: number; height?: number }
// Interchange fields verified against a local Jianying 5.9 draft (version 360000).
// Media must already exist locally. Never write a cloud URL into a draft material path.
export function buildJianyingDraft(name: string, clips: readonly JianyingClip[], uuid: () => string = () => crypto.randomUUID()) {
  if (!clips.length) throw new Error('没有已完成的视频可导出');
  let cursor = 0;
  const videos = [], segments = [];
  for (const clip of clips) {
    if (!clip.path || /^https?:/i.test(clip.path) || !Number.isFinite(clip.seconds) || clip.seconds <= 0) throw new Error('视频路径或实际时长无效');
    const duration = Math.round(clip.seconds * 1e6), id = uuid();
    videos.push({ id, type: 'video', path: clip.path, material_name: clip.name, duration,
      width: clip.width || 1920, height: clip.height || 1080, has_audio: true,
      crop_ratio:'free', crop_scale:1, crop:{upper_left_x:0,upper_left_y:0,upper_right_x:1,upper_right_y:0,lower_left_x:0,lower_left_y:1,lower_right_x:1,lower_right_y:1},
      source:0, source_platform:0, local_id:'', material_id:'', material_url:'', reverse_path:'', category_id:'', category_name:'', picture_from:'none' });
    segments.push({ id:uuid(), material_id:id, source_timerange:{start:0,duration}, target_timerange:{start:cursor,duration},
      speed:1, volume:1, last_nonzero_volume:1, visible:true, reverse:false, track_attribute:0, track_render_index:0, render_index:0,
      extra_material_refs:[], common_keyframes:[], keyframe_refs:[], group_id:'',
      clip:{alpha:1,flip:{horizontal:false,vertical:false},rotation:0,scale:{x:1,y:1},transform:{x:0,y:0}},uniform_scale:{on:true,value:1} });
    cursor += duration;
  }
  const id=uuid(), now=Math.floor(Date.now()/1000), first=videos[0];
  const draft={ id,name,duration:cursor,version:360000,new_version:'139.0.0',fps:30,create_time:now,update_time:now,
    canvas_config:{width:first.width,height:first.height,ratio:'original'},color_space:0,
    config:{maintrack_adsorb:true,video_mute:false,material_save_mode:0},
    platform:{app_id:3704,app_source:'lv',app_version:'5.9.0',os:'windows',os_version:''},
    materials:{videos,audios:[],texts:[],stickers:[],effects:[],transitions:[],speeds:[]},
    keyframes:{videos:[],audios:[],texts:[],stickers:[],effects:[],filters:[],adjusts:[],handwrites:[]},
    tracks:[{id:uuid(),type:'video',attribute:0,flag:0,is_default_name:true,name:'',segments}],relationships:[],extra_info:'' };
  const meta={draft_id:id,draft_name:name,draft_fold_path:'',draft_root_path:'',draft_json_file:'draft_content.json',draft_cover:'',draft_is_invisible:false,draft_type:'',draft_materials:[],tm_draft_create:now*1e6,tm_draft_modified:now*1e6,tm_duration:cursor};
  return {draft,meta};
}
