"""Upload the one verified Fabric 26.4 file; credentials stay in Actions secrets."""
from pathlib import Path
import hashlib,json,os,urllib.request,urllib.error,uuid

ROOT=Path(__file__).resolve().parents[1]
PLAN=ROOT/'tools/fabric-26.4-release.json'
STATE=ROOT/'build/curseforge-26.4/upload-state.json'

def request(url,token='',data=None,ctype=None):
    headers={'Accept':'application/json','User-Agent':'e4steam-26.4-publisher'}
    if token:headers['X-Api-Token']=token
    if ctype:headers['Content-Type']=ctype
    try:
        with urllib.request.urlopen(urllib.request.Request(url,data=data,headers=headers),timeout=180) as response:
            return json.load(response)
    except urllib.error.HTTPError as error:
        raise RuntimeError('CurseForge HTTP '+str(error.code)) from None
    except (TimeoutError,urllib.error.URLError):
        raise RuntimeError('Network outcome uncertain; inspect upload journal before retrying') from None

def main():
    plan=json.loads(PLAN.read_text())
    assert plan['projectID']==1633302 and plan['minecraft']=='26.4' and plan['loader']=='fabric'
    expected='https://github.com/Kamilhik/e4steam/releases/download/'+plan['tag']+'/'+plan['filename']
    assert expected==plan['url']
    target=ROOT/'build/curseforge-26.4'/plan['filename'];target.parent.mkdir(parents=True,exist_ok=True)
    if not target.exists():
        with urllib.request.urlopen(expected,timeout=180) as response:target.write_bytes(response.read())
    assert hashlib.sha256(target.read_bytes()).hexdigest()==plan['sha256']
    state=json.loads(STATE.read_text()) if STATE.exists() else {}
    if state.get('fileID'):
        assert state['sha256']==plan['sha256'];print('Already accepted file ID:',state['fileID']);return
    assert state.get('status')!='request_started','Previous upload has an uncertain outcome; do not duplicate it'
    token=os.environ['CURSEFORGE_API_TOKEN']
    versions=request('https://minecraft.curseforge.com/api/game/versions',token)
    if isinstance(versions,dict):versions=versions.get('data',versions.get('versions',[]))
    kinds=request('https://minecraft.curseforge.com/api/game/version-types',token)
    if isinstance(kinds,dict):kinds=kinds.get('data',kinds.get('types',[]))
    wanted={'26.4','Fabric','Client','Server'}
    relevant=[r for r in versions if r.get('name') in wanted]
    kind_ids={r.get('gameVersionTypeID') for r in relevant}
    print('Relevant version tags:',json.dumps(relevant),flush=True)
    print('Version types:',json.dumps([r for r in kinds if r.get('id') in kind_ids]),flush=True)
    ids=[]
    for name in ['26.4','Fabric','Client','Server']:
        type_slug=('minecraft-'+plan['minecraft'].replace('.', '-')) if name==plan['minecraft'] else ('modloader' if name=='Fabric' else 'environment')
        accepted_types={r['id'] for r in kinds if r.get('slug')==type_slug}
        rows=[r for r in versions if r.get('name')==name and r.get('gameVersionTypeID') in accepted_types]
        if len(rows)!=1:raise RuntimeError('Required CurseForge tag unavailable or ambiguous: '+name)
        ids.append(rows[0]['id'])
    metadata={'changelog':plan['notes'],'changelogType':'markdown','displayName':'e4steam 0.3.9-26.4.1 — Fabric 26.4',
              'gameVersions':ids,'releaseType':'release','relations':{'projects':[{'slug':'fabric-api','projectID':306612,'type':'requiredDependency'}]}}
    boundary='e4steam'+uuid.uuid4().hex
    body=(f'--{boundary}\r\nContent-Disposition: form-data; name="metadata"\r\nContent-Type: application/json\r\n\r\n'.encode()+json.dumps(metadata).encode()
          +f'\r\n--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="{target.name}"\r\nContent-Type: application/java-archive\r\n\r\n'.encode()
          +target.read_bytes()+f'\r\n--{boundary}--\r\n'.encode())
    state={'status':'request_started','sha256':plan['sha256'],'filename':target.name,'projectID':1633302}
    STATE.write_text(json.dumps(state,indent=2))
    try: result=request('https://minecraft.curseforge.com/api/projects/1633302/upload-file',token,body,'multipart/form-data; boundary='+boundary)
    except Exception as error:
        # A definite HTTP rejection can safely be reviewed; a timeout keeps the uncertain marker.
        if str(error).startswith('CurseForge HTTP '):state['status']=str(error);STATE.write_text(json.dumps(state,indent=2))
        raise
    assert isinstance(result.get('id'),int),'Upload returned no file ID; inspect journal before retrying'
    state.update(status='accepted',fileID=result['id']);STATE.write_text(json.dumps(state,indent=2))
    print('Accepted CurseForge file ID:',result['id'],'(moderation may be pending)')
    summary=os.environ.get('GITHUB_STEP_SUMMARY')
    if summary:Path(summary).write_text('Fabric 26.4 accepted: https://www.curseforge.com/minecraft/mc-mods/e4steam/files/'+str(result['id'])+'\n')

if __name__=='__main__':main()
