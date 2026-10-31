"""Receive explicitly requested local projects using the platform's audited import command.

No generation, provider calls, forged login sessions or business SQL writes. The local
database operator calls ProjectImportCommand; verification requires an explicitly
supplied existing VIMIX_EXISTING_SESSION_TOKEN, checked through the account API.
Tokens and database credentials remain in process memory and are never logged.
"""
from __future__ import annotations
import argparse, datetime as dt, hashlib, json, os, shutil, subprocess, sys, urllib.request, urllib.error, uuid
from pathlib import Path

ROOT=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(ROOT/'database'))

def session_for(user_id: int):
    token=os.environ.get('VIMIX_EXISTING_SESSION_TOKEN')
    if not token:raise RuntimeError('Supply an existing VIMIX_EXISTING_SESSION_TOKEN for the requested account; desktop storage and SQL login sessions are never searched')
    if api(token,'/me').get('id')!=user_id:raise RuntimeError('The supplied existing session belongs to another account')
    return token

def api(token,path,body=None,method='GET'):
    headers={'Authorization':'Bearer '+token,'Content-Type':'application/json'}
    req=urllib.request.Request('http://127.0.0.1:18080/api/v1'+path,
        None if body is None else json.dumps(body,ensure_ascii=False).encode(),headers,method=method)
    opener=urllib.request.build_opener(urllib.request.ProxyHandler({}))
    try:
        with opener.open(req,timeout=45) as response:value=json.load(response)
    except urllib.error.HTTPError as error:
        value=json.load(error);raise RuntimeError(f"{method} {path}: {value.get('code')}: {value.get('message')}") from None
    if value.get('code')!='OK':raise RuntimeError(value.get('code'))
    return value['data']

def snapshot(source,projects,target):
    import manage_db
    placeholders=','.join(['%s']*len(projects)); project_filter=f'project_id IN ({placeholders})'
    with manage_db.connect(manage_db.load_target(None),True) as conn,conn.cursor() as cursor:
        cursor.execute(f'SELECT id FROM business_task WHERE {project_filter} ORDER BY id',tuple(projects));tasks=[row[0] for row in cursor.fetchall()]
        cursor.execute(f'SELECT DISTINCT authorization_id FROM business_task WHERE {project_filter} AND authorization_id IS NOT NULL ORDER BY authorization_id',tuple(projects));auth=[row[0] for row in cursor.fetchall()]
        queries={
          'project':(f'id IN ({placeholders})',projects),
          'project_message':(project_filter,projects),'plan_version':(project_filter,projects),
          'project_studio_document':(project_filter,projects),'project_canvas_element':(project_filter,projects),
          'project_element_binding':(project_filter,projects),'project_audio_settings':(project_filter,projects),
          'project_audio_track':(project_filter,projects),'business_task':(project_filter,projects),
          'task_step':('task_id IN ('+','.join(['%s']*len(tasks))+')',tasks),
          'agent_unit':(project_filter,projects),
          'asset':('user_id=%s',[source]),'asset_profile':('user_id=%s',[source]),
          'reference_video':('user_id=%s',[source]),'video_analysis':('user_id=%s',[source]),
          'final_work':(project_filter,projects),
          'credit_account':('user_id IN (%s,%s)',[source,target]),
          'credit_batch':('user_id IN (%s,%s)',[source,target]),
          'credit_ledger':('user_id IN (%s,%s)',[source,target]),
        }
        for table in ['billing_authorization','reservation_allocation','usage_call','sdk_billing_call']:
            column='id' if table=='billing_authorization' else 'authorization_id'
            queries[table]=(column+' IN ('+','.join(['%s']*len(auth))+')',auth)
        result={}
        for table,(where,values) in queries.items():
            cursor.execute(f'SELECT * FROM `{table}` WHERE {where}',tuple(values));rows=cursor.fetchall()
            canonical=sorted(json.dumps(row,default=str,ensure_ascii=False,separators=(',',':')) for row in rows)
            result[table]={'count':len(rows),'sha256':hashlib.sha256('\n'.join(canonical).encode()).hexdigest()}
    return result

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--source',type=int,required=True);parser.add_argument('--target',type=int,required=True)
    parser.add_argument('--projects',type=int,nargs='+',required=True)
    parser.add_argument('--stage',choices=['prepare','check','execute','verify'],required=True)
    parser.add_argument('--run',action='store_true',help='仅execute阶段需要：显式执行跨账号项目导入写入，保留原请求收据')
    parser.add_argument('--journal',type=Path,default=ROOT/'logs/real-project-record-import.json')
    args=parser.parse_args();journal=args.journal.resolve()
    if args.stage=='execute' and not args.run:parser.error('execute阶段必须显式指定--run；先使用prepare/check核对原请求')
    import manage_db
    state=json.loads(journal.read_text(encoding='utf-8')) if journal.exists() else {
      'sourceUserId':args.source,'targetUserId':args.target,'sourceProjectIds':sorted(args.projects),
      'requestKey':'project-import-'+uuid.uuid4().hex,'createdAt':dt.datetime.now(dt.timezone.utc).isoformat()}
    assert (state['sourceUserId'],state['targetUserId'],state['sourceProjectIds'])==(args.source,args.target,sorted(args.projects)),'A journal cannot be reused for another request'
    def save():journal.parent.mkdir(parents=True,exist_ok=True);journal.write_text(json.dumps(state,ensure_ascii=False,indent=2),encoding='utf-8')
    request_file=ROOT/'data/acceptance'/f"{state['requestKey']}.json";request_file.parent.mkdir(parents=True,exist_ok=True)
    request={'sourceUserId':args.source,'targetUserId':args.target,'projectIds':state['sourceProjectIds'],'requestKey':state['requestKey'],
      'reason':'用户明确要求将已生成的完整项目导入当前账号，保留真实来源历史，可继续编辑生成；不新增模型调用，不迁移费用身份。'}
    request_file.write_text(json.dumps(request,ensure_ascii=False),encoding='utf-8');state['requestFile']=str(request_file)
    if args.stage=='prepare':
        token=session_for(args.target);profile=api(token,'/me');assert profile['id']==args.target
        state['targetProfile']={key:profile.get(key) for key in ['id','accountName','nickname']}
        before=snapshot(args.source,args.projects,args.target)
        for table,previous in state.get('before',{}).items():assert before[table]==previous,'Source state changed after the original preflight'
        state['before']=before;state['targetBusinessTasksBefore']=None
        with manage_db.connect(manage_db.load_target(None),True) as conn,conn.cursor() as cursor:
            cursor.execute('SELECT COUNT(*) FROM business_task WHERE user_id=%s',(args.target,));state['targetBusinessTasksBefore']=cursor.fetchone()[0]
        save();print(json.dumps({'stage':'prepare','targetProfile':state['targetProfile'],'requestKey':state['requestKey']},ensure_ascii=False));return
    assert state.get('before'),'Run prepare first; original fingerprints are required'
    if args.stage in {'check','execute'}:
        cp_dir=ROOT/'data/temporary/project-import-command-check';cp=str(cp_dir/'target/classes')+os.pathsep+(cp_dir/'classpath.txt').read_text().strip()
        env=os.environ.copy();env['VIMIX_DATA_DIR']=str(ROOT/'data');env['VIMIX_LOG_DIR']=str(ROOT/'logs');env['PYTHONIOENCODING']='utf-8'
        mode='--check' if args.stage=='check' else '--execute'
        java=(str(Path(env['JAVA_HOME'])/'bin'/('java.exe' if os.name=='nt' else 'java'))
              if env.get('JAVA_HOME') else shutil.which('java') or 'java')
        result=subprocess.run([java,'-cp',cp,
            'com.vimix.workbench.service.ProjectImportCommand',mode,str(request_file)],cwd=ROOT,env=env,
            text=True,encoding='utf-8',errors='replace',capture_output=True,timeout=180)
        (ROOT/f'logs/project-import-command-{args.stage}.log').write_text(result.stdout+'\n'+result.stderr,encoding='utf-8')
        marker='PROJECT_IMPORT_CHECK ' if args.stage=='check' else 'PROJECT_IMPORT_RESULT '
        line=next((line for line in result.stdout.splitlines() if line.startswith(marker)),None)
        if result.returncode or line is None:raise RuntimeError(f'Import command {args.stage} did not complete; inspect its local log, retain the original request key')
        outcome=json.loads(line[len(marker):]);state[args.stage]=outcome
        after=snapshot(args.source,args.projects,args.target);assert after==state['before'],'Original history or either account billing changed'
        with manage_db.connect(manage_db.load_target(None),True) as conn,conn.cursor() as cursor:
            cursor.execute('SELECT COUNT(*) FROM business_task WHERE user_id=%s',(args.target,));assert cursor.fetchone()[0]==state['targetBusinessTasksBefore'],'Import created a business task'
            if args.stage=='check':
                cursor.execute('SELECT COUNT(*) FROM project_import_request WHERE target_user_id=%s AND request_key=%s',(args.target,state['requestKey']));assert cursor.fetchone()[0]==0,'Check left a committed import'
        state[args.stage+'OriginalHistoryAndBillingUnchanged']=True;save();print(json.dumps({'stage':args.stage,**outcome},ensure_ascii=False));return
    token=session_for(args.target);assert api(token,'/me')['id']==args.target
    assert state.get('execute'),'Import has not been committed'
    results=[]
    for item in state['execute']['projects']:
        project_id=item['targetProjectId'];detail=api(token,f'/projects/{project_id}');assert detail['project']['userId']==args.target
        listing=api(token,f"/projects?workspace={item['workspace']}");assert any(p['id']==project_id for p in listing)
        history=api(token,f'/projects/{project_id}/import-history');assert history['sourceProjectId']==item['sourceProjectId']
        plans=api(token,f'/projects/{project_id}/plans');row={'sourceProjectId':item['sourceProjectId'],'targetProjectId':project_id,'workspace':item['workspace'],
            'sourceHistoryTasks':len(history['tasks']),'ownedPlans':len(plans),'title':detail['project']['title']}
        if item['workspace']=='STUDIO':
            doc=api(token,f'/projects/{project_id}/studio');row['studioRevision']=doc['revision'];row['studioAssets']=len(doc['document']['assets']);row['studioShots']=len(doc['document']['shots'])
            response=api(token,f'/projects/{project_id}/studio',{'expectedRevision':doc['revision'],'document':doc['document']},'PUT')
            assert response['revision']>=doc['revision']
            assert response['document']['script']==doc['document']['script']
            assert [(a['id'],a.get('assetId')) for a in response['document']['assets']]==[(a['id'],a.get('assetId')) for a in doc['document']['assets']]
            assert [(a['id'],a.get('videoAssetId'),a.get('imageAssetId')) for a in response['document']['shots']]==[(a['id'],a.get('videoAssetId'),a.get('imageAssetId')) for a in doc['document']['shots']]
            row['sameDocumentEditable']=True;row['editableSaveRevision']=response['revision']
        else:
            latest=detail['latestPlan'];assert latest;plan=api(token,f"/plans/{latest['id']}")
            quote=api(token,f"/plans/{latest['id']}/quote?stage=SMART");assert not quote['blockers'],quote['blockers']
            row.update({'latestPlanId':latest['id'],'latestPlanStatus':plan['plan']['status'],'durationMs':sum(s['durationMs'] for s in plan['shots']),
                'quoteBlockers':quote['blockers'],'quoteTotalMicro':quote['totalMicro'],'quotedOnly':True})
        results.append(row)
    assert snapshot(args.source,args.projects,args.target)==state['before'],'Original history or billing changed during verification'
    state['verification']=results;state['verifiedAt']=dt.datetime.now(dt.timezone.utc).isoformat();save();print(json.dumps(results,ensure_ascii=False))

if __name__=='__main__':main()
