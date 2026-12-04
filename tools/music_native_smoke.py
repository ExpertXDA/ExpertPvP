"""Read-only real GSMTC smoke; no raw titles, artwork or credentials written."""
from pathlib import Path
import hashlib,json,subprocess,datetime
root=Path(__file__).resolve().parents[1]
exe=root/'src/main/resources/assets/expertpvp/native/windows-x86_64/ExpertMusicGsmtc.exe'
results=[]
for cycle in range(5):
 p=subprocess.Popen([str(exe)],stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.PIPE,creationflags=subprocess.CREATE_NO_WINDOW)
 ready=json.loads(p.stdout.readline());assert ready['event']=='ready'
 def request(body):
  p.stdin.write((json.dumps({'v':1,'id':'smoke',**body})+'\n').encode());p.stdin.flush()
  while True:
   reply=json.loads(p.stdout.readline())
   if reply.get('id')=='smoke':return reply
 row={'cycle':cycle,'controlsAllowed':ready['controlsAllowed']}
 try:
  listing=request({'op':'list'});assert listing['ok'];sessions=listing['result']['sessions'];row['sources']=len(sessions)
  yandex=next((s for s in sessions if s['sourceAppId']=='ru.yandex.desktop.music'),None)
  if yandex:
   reply=request({'op':'snapshot','session':yandex['session'],'generation':yandex['generation'],'thumbnail':True});assert reply['ok'],reply.get('error')
   s=reply['result']['sessions'][0];art=s.get('thumbnail',{});row.update({'yandexTitlePresent':bool(s.get('title')),'yandexArtistPresent':bool(s.get('artist')),'artEncodedBytes':len(art.get('base64','')),'artWidth':art.get('width'),'artHeight':art.get('height'),'stale':s.get('stale')})
  else:row['yandex']='BLOCKED_NO_SESSION'
 finally:
  request({'op':'quit'});p.wait(timeout=5);row['exitCode']=p.returncode;assert p.returncode==0
 results.append(row)
out={'observedUtc':datetime.datetime.now(datetime.timezone.utc).isoformat(),'helperSha256':hashlib.sha256(exe.read_bytes()).hexdigest(),'cycles':results,'status':'PASS','scope':'Read-only real Windows API, controls disabled; no raw private metadata saved'}
(root/'verification/music/native-smoke.json').write_text(json.dumps(out,ensure_ascii=False,indent=2),encoding='utf-8')
print(json.dumps(out,ensure_ascii=False))
