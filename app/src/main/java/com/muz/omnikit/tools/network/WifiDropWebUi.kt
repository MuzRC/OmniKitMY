package com.muz.omnikit.tools.network

object WifiDropWebUi {

    fun buildHtmlPage(deviceHostLabel: String, pinRequired: Boolean): String {
        val safeHost = deviceHostLabel
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")

        return """<!DOCTYPE html>
<html lang="ms">
<head>
<meta charset="utf-8"/>
<meta name="viewport" content="width=device-width,initial-scale=1"/>
<title>OmniKitMY • Wi-Fi Drop</title>
<style>
:root{
  --bg:#09111F;--card:#101B30;--card2:#162440;--border:#26395C;
  --text:#F1F5F9;--muted:#94A3B8;--accent:#0EA5E9;--accent2:#38BDF8;
  --ok:#10B981;--warn:#F59E0B;--err:#EF4444;
}
*{box-sizing:border-box}
body{
  margin:0;min-height:100vh;background:var(--bg);color:var(--text);
  font-family:system-ui,-apple-system,Segoe UI,Roboto,sans-serif;
  padding:20px 16px 40px;
}
.wrap{max-width:780px;margin:0 auto}
.topbar{
  display:flex;align-items:center;justify-content:space-between;gap:12px;
  flex-wrap:wrap;margin-bottom:18px;
}
.brand{display:flex;align-items:center;gap:10px}
.dot{
  width:11px;height:11px;border-radius:50%;background:var(--ok);
  box-shadow:0 0 12px var(--ok);
}
h1{margin:0;font-size:20px;letter-spacing:.2px}
.sub{font-size:12px;color:var(--muted);margin-top:2px}
.pill{
  display:inline-flex;align-items:center;gap:6px;padding:6px 12px;border-radius:999px;
  background:#0F3559;color:var(--accent2);font-size:12px;font-weight:700;
}
.btn{
  border:none;border-radius:12px;padding:11px 16px;font-weight:700;font-size:14px;
  cursor:pointer;transition:.15s;display:inline-flex;align-items:center;justify-content:center;gap:8px;
  text-decoration:none;
}
.btn-primary{background:var(--accent);color:#fff}
.btn-primary:hover{background:#0284C7}
.btn-ghost{background:var(--card2);color:var(--text);border:1px solid var(--border)}
.btn-ghost:hover{border-color:var(--accent2)}
.btn-danger{background:rgba(239,68,68,.16);color:#FCA5A5;border:1px solid rgba(239,68,68,.4)}
.btn-danger:hover{background:rgba(239,68,68,.28)}
.card{
  background:var(--card);border:1px solid var(--border);border-radius:20px;
  padding:20px;margin-bottom:16px;box-shadow:0 14px 36px rgba(0,0,0,.35);
}
.card-title{
  display:flex;align-items:center;justify-content:space-between;gap:10px;
  margin:0 0 14px;font-size:16px;font-weight:700;
}
.hidden{display:none!important}

/* PIN Gate */
.pin-box{max-width:400px;margin:48px auto;text-align:center}
.pin-input{
  width:100%;font-size:28px;letter-spacing:14px;text-align:center;font-weight:800;
  padding:14px 16px;border-radius:14px;border:1px solid var(--border);
  background:var(--card2);color:var(--text);outline:none;margin:14px 0;
  font-family:ui-monospace,Consolas,monospace;
}
.pin-input:focus{border-color:var(--accent2)}
.err-msg{color:#FCA5A5;font-size:13px;min-height:20px;margin-bottom:8px}

/* Dropzone */
.dropzone{
  border:2px dashed #33507D;border-radius:16px;padding:30px 18px;text-align:center;
  background:rgba(14,165,233,.05);cursor:pointer;transition:.15s;
}
.dropzone.dragover{border-color:var(--accent2);background:rgba(56,189,248,.14)}
.dropzone h3{margin:0 0 6px;font-size:16px}
.dropzone p{margin:0;color:var(--muted);font-size:13px}
.queue{margin-top:14px;display:flex;flex-direction:column;gap:10px}
.q-item{
  background:var(--card2);border:1px solid var(--border);border-radius:14px;padding:12px 14px;
}
.q-head{display:flex;justify-content:space-between;gap:10px;font-size:13px;margin-bottom:8px}
.q-name{font-weight:600;word-break:break-all}
.q-stat{color:var(--accent2);white-space:nowrap;font-weight:700}
.bar{height:8px;background:#0B1426;border-radius:999px;overflow:hidden}
.bar-fill{height:100%;width:0%;background:linear-gradient(90deg,#0284C7,#38BDF8);transition:width .12s}
.bar-fill.done{background:var(--ok)}
.bar-fill.fail{background:var(--err)}

/* File list */
.file-list{display:flex;flex-direction:column;gap:10px}
.file-row{
  display:flex;align-items:center;justify-content:space-between;gap:12px;flex-wrap:wrap;
  background:var(--card2);border:1px solid var(--border);border-radius:14px;padding:12px 14px;
}
.file-info{min-width:0;flex:1}
.file-name{font-weight:600;font-size:14px;word-break:break-all}
.file-meta{font-size:12px;color:var(--muted);margin-top:3px}
.empty{color:var(--muted);font-size:13px;text-align:center;padding:18px 8px}
.footer-note{text-align:center;font-size:12px;color:var(--muted);margin-top:14px}
</style>
</head>
<body>
<div class="wrap">
  <div class="topbar">
    <div class="brand">
      <span class="dot"></span>
      <div>
        <h1>OmniKitMY • Wi-Fi Drop</h1>
        <div class="sub">Host: $safeHost • 100% Offline LAN (0 MB Data SIM)</div>
      </div>
    </div>
    <div style="display:flex;align-items:center;gap:8px">
      <span class="pill" id="connBadge">LAN Aktif</span>
      <button class="btn btn-danger hidden" id="logoutBtn" onclick="doLogout()">Log Keluar</button>
    </div>
  </div>

  <!-- PIN LOCK SCREEN -->
  <div class="card pin-box hidden" id="pinCard">
    <div class="pill" style="margin-bottom:10px">KESELAMATAN SESI</div>
    <h2 style="margin:6px 0 4px;font-size:20px">Masukkan PIN 4-Digit</h2>
    <p class="sub" style="font-size:13px">Semak kod PIN yang terpapar pada skrin OmniKitMY telefon anda.</p>
    <input id="pinInput" class="pin-input" type="password" inputmode="numeric" maxlength="4" placeholder="••••" autocomplete="off"/>
    <div class="err-msg" id="pinErr"></div>
    <button class="btn btn-primary" style="width:100%" onclick="submitPin()">Buka Akses</button>
  </div>

  <!-- MAIN WORKSPACE -->
  <div id="mainArea" class="hidden">
    <!-- UPLOAD: LAPTOP -> PHONE -->
    <div class="card">
      <div class="card-title">
        <span>Hantar Fail ke Telefon (Laptop → Telefon)</span>
        <span class="sub">Simpan ke Downloads/OmniKitMY</span>
      </div>
      <div class="dropzone" id="dropzone" onclick="document.getElementById('filePicker').click()">
        <h3>Seret &amp; Lepas Fail Di Sini</h3>
        <p>Atau klik untuk pilih satu atau banyak fail sekaligus (gambar, PDF, Excel, APK, ZIP, video)</p>
      </div>
      <input type="file" id="filePicker" multiple class="hidden"/>
      <div class="queue" id="uploadQueue"></div>
    </div>

    <!-- DOWNLOAD: PHONE -> LAPTOP -->
    <div class="card">
      <div class="card-title">
        <span>Muat Turun dari Telefon (Telefon → Laptop)</span>
        <button class="btn btn-ghost" style="padding:7px 12px;font-size:12px" onclick="loadSharedFiles()">Muat Semula</button>
      </div>
      <div class="file-list" id="sharedList">
        <div class="empty">Memuatkan senarai fail...</div>
      </div>
    </div>

    <div class="footer-note">
      Selesai pindah fail? Tekan <b>Log Keluar</b> di atas atau tekan <b>Henti &amp; Keluar</b> di telefon untuk tutup port sepenuhnya.
    </div>
  </div>
</div>

<script>
let authToken = sessionStorage.getItem('omnikit_token') || '';
let pinRequired = ${if (pinRequired) "true" else "false"};
let uploadBusy = false;
const pendingUploads = [];

function fmtBytes(b){
  if(b == null || b < 0) return '--';
  if(b >= 1073741824) return (b/1073741824).toFixed(2)+' GB';
  if(b >= 1048576) return (b/1048576).toFixed(2)+' MB';
  if(b >= 1024) return (b/1024).toFixed(1)+' KB';
  return b+' B';
}

function escapeHtml(s){
  return String(s).replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;').replace(/"/g,'&quot;');
}

function authHeaders(){
  return authToken ? {'X-Auth-Token': authToken} : {};
}

async function checkStatus(){
  try{
    const res = await fetch('/api/status', {headers: authHeaders(), cache:'no-store'});
    const data = await res.json();
    pinRequired = !!data.pinRequired;
    if(!pinRequired || data.authenticated){
      showWorkspace();
    } else {
      showPinGate();
    }
  } catch(e){
    document.getElementById('connBadge').textContent = 'Terputus';
  }
}

function showPinGate(){
  document.getElementById('pinCard').classList.remove('hidden');
  document.getElementById('mainArea').classList.add('hidden');
  document.getElementById('logoutBtn').classList.add('hidden');
  const inp = document.getElementById('pinInput');
  inp.value = '';
  setTimeout(()=>inp.focus(), 60);
}

function showWorkspace(){
  document.getElementById('pinCard').classList.add('hidden');
  document.getElementById('mainArea').classList.remove('hidden');
  if(pinRequired){
    document.getElementById('logoutBtn').classList.remove('hidden');
  } else {
    document.getElementById('logoutBtn').classList.add('hidden');
  }
  loadSharedFiles();
}

async function submitPin(){
  const pin = document.getElementById('pinInput').value.trim();
  const errEl = document.getElementById('pinErr');
  errEl.textContent = '';
  if(pin.length !== 4){
    errEl.textContent = 'Sila masukkan tepat 4 digit PIN.';
    return;
  }
  try{
    const res = await fetch('/api/auth', {
      method: 'POST',
      headers: {'Content-Type':'text/plain; charset=utf-8'},
      body: pin
    });
    const data = await res.json();
    if(res.ok && data.ok){
      authToken = data.token || '';
      sessionStorage.setItem('omnikit_token', authToken);
      showWorkspace();
    } else {
      errEl.textContent = data.error || 'PIN tidak sah.';
      document.getElementById('pinInput').select();
    }
  } catch(e){
    errEl.textContent = 'Gagal berhubung dengan pelayan telefon.';
  }
}

async function doLogout(){
  try{
    await fetch('/api/logout', {method:'POST', headers: authHeaders()});
  } catch(e){}
  authToken = '';
  sessionStorage.removeItem('omnikit_token');
  showPinGate();
}

async function loadSharedFiles(){
  const box = document.getElementById('sharedList');
  try{
    const res = await fetch('/api/files', {headers: authHeaders(), cache:'no-store'});
    if(res.status === 401){
      authToken = '';
      sessionStorage.removeItem('omnikit_token');
      showPinGate();
      return;
    }
    const data = await res.json();
    const files = data.files || [];
    if(!files.length){
      box.innerHTML = '<div class="empty">Tiada fail dipilih di telefon lagi. Tekan "Pilih Fail" pada OmniKitMY untuk kongsi ke laptop.</div>';
      return;
    }
    const tokenQ = authToken ? ('?token=' + encodeURIComponent(authToken)) : '';
    box.innerHTML = files.map(f => `
      <div class="file-row">
        <div class="file-info">
          <div class="file-name">${'$'}{escapeHtml(f.name)}</div>
          <div class="file-meta">${'$'}{fmtBytes(f.size)} • Dimuat turun ${'$'}{f.downloads}x</div>
        </div>
        <a class="btn btn-primary" href="/api/download/${'$'}{encodeURIComponent(f.id)}${'$'}{tokenQ}">Muat Turun</a>
      </div>
    `).join('');
  } catch(e){
    box.innerHTML = '<div class="empty">Sambungan ke telefon terhenti. Pastikan pelayan Wi-Fi Drop masih aktif.</div>';
  }
}

function enqueueFiles(fileList){
  for(const f of fileList){
    const id = 'q_' + Math.random().toString(36).slice(2,9);
    const el = document.createElement('div');
    el.className = 'q-item';
    el.id = id;
    el.innerHTML = `
      <div class="q-head">
        <span class="q-name">${'$'}{escapeHtml(f.name)} (${'$'}{fmtBytes(f.size)})</span>
        <span class="q-stat" id="${'$'}{id}_st">Menunggu...</span>
      </div>
      <div class="bar"><div class="bar-fill" id="${'$'}{id}_bar"></div></div>
    `;
    document.getElementById('uploadQueue').prepend(el);
    pendingUploads.push({file: f, id});
  }
  processUploadQueue();
}

function processUploadQueue(){
  if(uploadBusy || !pendingUploads.length) return;
  uploadBusy = true;
  const item = pendingUploads.shift();
  uploadSingleFile(item.file, item.id).finally(()=>{
    uploadBusy = false;
    processUploadQueue();
  });
}

function uploadSingleFile(file, domId){
  return new Promise((resolve)=>{
    const st = document.getElementById(domId + '_st');
    const bar = document.getElementById(domId + '_bar');
    const xhr = new XMLHttpRequest();
    const startTs = Date.now();

    xhr.open('POST', '/api/upload', true);
    xhr.setRequestHeader('Content-Type', 'application/octet-stream');
    xhr.setRequestHeader('X-File-Name', encodeURIComponent(file.name));
    if(file.type) xhr.setRequestHeader('X-File-Mime', file.type);
    if(authToken) xhr.setRequestHeader('X-Auth-Token', authToken);

    xhr.upload.onprogress = (ev)=>{
      if(ev.lengthComputable && ev.total > 0){
        const pct = Math.min(100, Math.round((ev.loaded / ev.total) * 100));
        const sec = Math.max(0.2, (Date.now() - startTs) / 1000);
        const mbps = (ev.loaded / 1048576 / sec).toFixed(1);
        bar.style.width = pct + '%';
        st.textContent = pct + '% • ' + mbps + ' MB/s';
      }
    };

    xhr.onload = ()=>{
      if(xhr.status === 401){
        bar.classList.add('fail');
        st.textContent = 'Sesi Tamat (PIN)';
        authToken = '';
        sessionStorage.removeItem('omnikit_token');
        showPinGate();
      } else if(xhr.status >= 200 && xhr.status < 300){
        bar.style.width = '100%';
        bar.classList.add('done');
        st.textContent = 'Selesai ✓';
      } else {
        bar.classList.add('fail');
        st.textContent = 'Gagal (' + xhr.status + ')';
      }
      resolve();
    };

    xhr.onerror = ()=>{
      bar.classList.add('fail');
      st.textContent = 'Ralat Rangkaian';
      resolve();
    };

    xhr.send(file);
  });
}

const dz = document.getElementById('dropzone');
const picker = document.getElementById('filePicker');
dz.addEventListener('dragover', (e)=>{ e.preventDefault(); dz.classList.add('dragover'); });
dz.addEventListener('dragleave', ()=> dz.classList.remove('dragover'));
dz.addEventListener('drop', (e)=>{
  e.preventDefault();
  dz.classList.remove('dragover');
  if(e.dataTransfer && e.dataTransfer.files.length) enqueueFiles(e.dataTransfer.files);
});
picker.addEventListener('change', ()=>{
  if(picker.files && picker.files.length) enqueueFiles(picker.files);
  picker.value = '';
});
document.getElementById('pinInput').addEventListener('keydown', (e)=>{
  if(e.key === 'Enter') submitPin();
});

checkStatus();
setInterval(()=>{
  if(!document.getElementById('mainArea').classList.contains('hidden')){
    loadSharedFiles();
  }
}, 4500);
</script>
</body>
</html>"""
    }
}
