import subprocess as sp, time, json, hashlib, urllib.request, websocket
PKG='br.com.vertex.calendario'
def adb(*a): return sp.run(['adb',*a],capture_output=True,text=True).stdout.strip()
def sh(c): return adb('shell',c)
def ff(*a): sp.run(['ffmpeg','-y','-loglevel','error',*a],check=True)
ff('-f','lavfi','-i','testsrc2=s=1280x720:r=30:d=30','-c:v','libx264','-profile:v','baseline','-pix_fmt','yuv420p','-b:v','4M','video.mp4')
ff('-f','lavfi','-i','testsrc2=s=800x600:d=1','-frames:v','1','foto.jpg')
ff('-f','lavfi','-i','sine=d=15','-c:a','libopus','voz.opus')
ff('-f','lavfi','-i','sine=f=600:d=15','-c:a','libmp3lame','som.mp3')
H={n:hashlib.sha256(open(n,'rb').read()).hexdigest() for n in ('video.mp4','foto.jpg','voz.opus','som.mp3')}
print(adb('install','-r','app/build/outputs/apk/debug/app-debug.apk'))
sh(f'appops set {PKG} MANAGE_EXTERNAL_STORAGE allow')
def abrir(cmd):
    for t in range(3):
        sh(cmd); time.sleep(8)
        if sh(f'pidof {PKG}'): return
for n,m in [('video.mp4','video/mp4'),('foto.jpg','image/jpeg'),('voz.opus','application/octet-stream'),('som.mp3','audio/mpeg')]:
    sh('mkdir -p /sdcard/Download/pasta'); adb('push',n,f'/sdcard/Download/pasta/{n}'); sh(f'am force-stop {PKG}')
    abrir(f'am start -W -n {PKG}/.ShareActivity -a android.intent.action.SEND -t {m} --grant-read-uri-permission --eu android.intent.extra.STREAM content://teste.arquivos/apelido/Download/pasta/{n}')
sh(f'am force-stop {PKG}'); abrir(f'am start -W -n {PKG}/.MainActivity')
ws=None; i=0
def conectar():
    global ws
    pid=sh(f'pidof {PKG}').split()[0]
    adb('forward','tcp:9222',f'localabstract:webview_devtools_remote_{pid}')
    pg=[p for p in json.load(urllib.request.urlopen('http://127.0.0.1:9222/json')) if 'calendario.local' in p['url']][0]
    ws=websocket.create_connection(pg['webSocketDebuggerUrl'],suppress_origin=True,timeout=90)
def ev(js):
    global i; i+=1
    ws.send(json.dumps({'id':i,'method':'Runtime.evaluate','params':{'expression':js,'awaitPromise':True,'returnByValue':True,'userGesture':True}}))
    while True:
        r=json.loads(ws.recv())
        if r.get('id')==i: return r['result']['result'].get('value')
def clicar(sel,t=1.5):
    ok=ev(f"(function(){{var e=document.querySelector('{sel}');if(!e)return false;e.click();return true}})()"); time.sleep(t)
    if not ok: print('NAO ACHEI',sel)
conectar(); ev("window.NB.call('pin.set','{\"pin\":\"1234\"}',9999)"); time.sleep(3); ev('location.reload()'); time.sleep(6)
ev("go('lockScreen');document.getElementById('lockPin').value='1234'"); clicar('#btnUnlock',4)
itens=lambda:ev('window.__app.state.meta.items')
ids={x['name']:x['id'] for x in itens()}; print(ids)
res={}
def igual(caminho,n): return sh(f'sha256sum "{caminho}" 2>/dev/null').split(' ')[0]==H[n]
texto=lambda:ev("document.getElementById('modalBox').innerText")
# um por um pelo menu
clicar(f'#recent [data-id="{ids["video.mp4"]}"]',3); ev("modal('mediaOptions')"); clicar('#mSave',8); print(texto())
res['video salvo identico']=igual('/sdcard/Movies/Restaurados/video.mp4','video.mp4')
clicar('#mCancel'); res['manter no cofre']='video.mp4' in [x['name'] for x in itens()]
ev("modal('mediaOptions')"); clicar('#mSave',8); res['segunda copia vira (1)']=igual('/sdcard/Movies/Restaurados/video (1).mp4','video.mp4')
clicar('#mOk',4); res['tirar do cofre']='video.mp4' not in [x['name'] for x in itens()]
res['voltou para a galeria']=ev('window.__app.state.stack.slice(-1)[0]')=='gallery'
# varios pela selecao
clicar('#btnLooseSelect')
for n in ('foto.jpg','voz.opus','som.mp3'): clicar(f'#selectGrid [data-id="{ids[n]}"]',0.5)
clicar('#btnSelSave',8); print(texto())
res['foto identica']=igual('/sdcard/Pictures/Restaurados/foto.jpg','foto.jpg')
res['opus identico, mesmo nome']=igual('/sdcard/Music/Restaurados/voz.opus','voz.opus')
res['mp3 identico']=igual('/sdcard/Music/Restaurados/som.mp3','som.mp3')
clicar('#mOk',4); res['selecao tirada do cofre']=itens()==[]
q=sh("content query --uri content://media/external/file --projection _data --where \"_data like '%Restaurados/%'\""); print(q)
for n in ('foto.jpg','voz.opus','som.mp3','video.mp4'): res['aparece na galeria do Android: '+n]=n in q
print(sh('ls -a /sdcard/Movies/Restaurados /sdcard/Music/Restaurados /sdcard/Pictures/Restaurados'))
print('RESUMO'); [print(('PASSOU ' if v else 'FALHOU ')+k) for k,v in res.items()]
