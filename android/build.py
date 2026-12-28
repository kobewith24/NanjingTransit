"""Build a signed standalone APK from first-party Java sources and Android SDK tools."""
from pathlib import Path
import argparse, gzip, hashlib, html, os, re, secrets, subprocess, sys, tempfile, zipfile
from pack_data import HERE, ROOT, OUT, DATA, RES, JAVA, JAVAC, JAVA_HOME, jackson, pack, run
from prepare import generate, GENERATED

SDK = Path(os.environ.get("ANDROID_SDK_ROOT") or os.environ.get("ANDROID_HOME") or ROOT/".cache/android-sdk")
TOOLS = SDK / "build-tools/36.0.0"
PLATFORM = SDK / "platforms/android-36/android.jar"
VERSION = re.search(r'<artifactId>nanjing-transit</artifactId><version>([^<]+)',(ROOT/"pom.xml").read_text()).group(1)
MIN=26
NAME="NanjingTransit-"+VERSION+".apk"
PACK_NAMES=("network.gz","shapes.gz","foot.gz")
D8=TOOLS/"lib/d8.jar"
SIGNER=TOOLS/"lib/apksigner.jar"


def tool(name):
    return TOOLS / (name+".exe" if os.name=="nt" else name)


def compile_app(smoke):
    pack()
    generate()
    data_version=(DATA/"checksum").read_text()[:16]
    (GENERATED/"MobileVersion.java").write_text(
        'package cn.njtransit; final class MobileVersion { static final String NAME="'+VERSION+
        '"; static final String DATA_VERSION="network-'+data_version+'"; }\n',encoding="utf8")
    files=sorted(GENERATED.glob("*.java"))+sorted((HERE/"java").rglob("*.java"))
    lib=os.pathsep.join(map(str,jackson()+[PLATFORM]))
    with tempfile.TemporaryDirectory(prefix="compile-",dir=OUT) as work:
        classes=Path(work)/"classes"
        classes.mkdir()
        run([JAVAC,"--release","17","-encoding","UTF-8","-proc:none","-cp",lib,"-d",classes,*files])
        if smoke:
            tests=Path(work)/"tests"
            cp=os.pathsep.join([str(classes),lib,str(tests)])
            run([JAVAC,"--release","17","-encoding","UTF-8","-cp",cp,"-d",tests,HERE/"test/Smoke.java"])
            run([JAVA,"-Xmx160m","-Dstdout.encoding=UTF-8","-cp",cp,"cn.njtransit.Smoke"])
        jar=OUT/"app.jar"
        with zipfile.ZipFile(jar,"w") as dest:
            for f in sorted(classes.rglob("*.class")):dest.write(f,f.relative_to(classes).as_posix())
        return jar


def dex(jar):
    code=OUT/"code.zip"
    with tempfile.TemporaryDirectory(prefix="dex-",dir=OUT) as work:
        stripped=[]
        for dependency in jackson():
            slim=Path(work)/dependency.name
            with zipfile.ZipFile(dependency) as src,zipfile.ZipFile(slim,"w") as dst:
                for name in src.namelist():
                    if name.endswith(".class") and name!="module-info.class" and not name.startswith("META-INF/"):
                        dst.writestr(name,src.read(name))
            stripped.append(slim)
        run([JAVA,"-Xmx1800m","-cp",D8,"com.android.tools.r8.D8","--release","--min-api",MIN,
             "--lib",PLATFORM,"--output",code,jar,*stripped])
    return code


def block_map(text):
    start=text.index("    const tiles=L.tileLayer(")
    end=text.index("    const pair=p=>[p.lng,p.lat]",start)
    text=text[:start]+"""    const archive=location.pathname==='/demo';
    const note=id('tile-note');
    addTransitBase(m).catch(()=>{note.textContent='本地简图暂不可用。';note.hidden=false;});
    const streetTiles=()=>{
      if(archive)return;
      const tiles=L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png',{
        minZoom:13,maxZoom:19,zIndex:2,updateWhenIdle:true,keepBuffer:1
      }).addTo(m);
      tiles.on('tileerror',()=>{note.hidden=false;});
      tiles.on('tileload',()=>{note.hidden=true;});
      m.on('zoomend',()=>{if(m.getZoom()<13)note.hidden=true;});
    };
    if(document.readyState==='complete')streetTiles();
    else window.addEventListener('load',streetTiles,{once:true});
    network.then(data=>{
      const tracks=L.polyline(data.tracks,{weight:2,color:'#61887b',interactive:false});
      const update=()=>{if(m.getZoom()>=11 && (archive || !note.hidden))tracks.addTo(m);else tracks.remove()};
      update();m.on('zoomend',update);
      new MutationObserver(update).observe(note,{attributes:true,attributeFilter:['hidden']});
    });
""" +text[end:]
    text=text.replace(".setView(flip(initial),17);",".setView(flip(initial),14);")
    return text.replace("title:'OpenStreetMap 街道图'","title:archive?'七市离线简图':'七市简图 · 放大看街道'")


def assets():
    www=RES/"static"
    yield "static/roads.bin",gzip.decompress((HERE/"roads.bin.gz").read_bytes())
    for item in sorted((RES/"network").iterdir()):
        if item.name not in {"nanjing.json.gz","foot.bin.gz"}:
            yield "network/"+item.name,item.read_bytes()
    for item in PACK_NAMES:
        yield "pack/"+item,(DATA/item).read_bytes()
    for source in sorted(www.rglob("*")):
        if not source.is_file():continue
        name=source.relative_to(www).as_posix()
        if name.startswith("vendor/maplibre") or name in {"sipailou-autumn.jpg","assistant.js","assistant.css","itinerary.js","itinerary.css"}:continue
        data=source.read_bytes()
        if name=="index.html":
            text=data.decode()
            # The embedded Android API is deliberately independent of desktop Ollama and sessions.
            text=re.sub(r'<!-- desktop-(journey|limits|itinerary) -->.*?<!-- /desktop-\1 -->','',text,flags=re.S)
            text=re.sub(r'<link rel="stylesheet" href="/assistant\.css[^"]*"><script defer src="/assistant\.js[^"]*"></script>', '',text)
            text=re.sub(r'<link rel="stylesheet" href="/itinerary\.css[^"]*"><script defer src="/itinerary\.js[^"]*"></script>', '',text)
            assert all(x not in text for x in ("assistant.js","journey-limits","itinerary.js","travel-nav"))
            text=text.replace('<link rel="stylesheet" href="/vendor/maplibre-gl.css"><script defer src="/vendor/maplibre-gl.js"></script>',
                              '<script defer src="/basemap.js"></script><script defer src="/phone.js"></script>')
            text=text.replace('</head>','<link rel="stylesheet" href="/phone.css"></head>')
            text=text.replace('<a class="credit"','<a id="phone-example" href="/demo">体验示例</a><a class="credit"')
            text=text.replace('玄武湖 · 梧桐大道　摄影署名','数据来源 / 署名')
            text=text.replace('悬停查看','轻触查看').replace('街道底图加载受限，仍可使用本地地铁线网选点。','在线街道图暂不可用，现显示本地简图。')
            assert 'phone.js' in text and 'maplibre-gl.js' not in text
            data=text.encode()
        elif name=="map-picker.js":
            text=data.decode()
            text=text[:text.index("  function vectorStyle()")]+text[text.index("  function rasterMap()"):]
            text=text[:text.index("    let prefix=")]+"    view=rasterMap();\n    status.textContent=view.title;\n"+text[text.index("    await regionMap.start"):]
            text=block_map(text)
            data=text.encode()
        elif name=="app.js":
            data=data.decode().replace("悬停查看路线，点击固定方案。","轻触到达时间查看换乘详情。").encode()
        elif name=="app.css":
            data=data.decode().replace('url("/sipailou-autumn.jpg")','none').encode()
        elif name=="data-sources.html":
            text=data.decode()
            text=text.replace('<main>', '<main style="padding-top:14px">',1)
            text=text.replace('<h2 id="coverage">','<p>安卓版内置七市道路和水系简图。街区级地图联网加载，历史演示使用本地简图。<a href="/licenses.html">开源许可</a></p><h2 id="coverage">',1)
            text=re.sub('<p>默认矢量底图.*?</p>', '<p>安卓版使用 Leaflet 展示本地矢量简图与在线街道图。© <a href="https://www.openstreetmap.org/copyright">OpenStreetMap contributors</a>，底图数据采用 ODbL。</p>', text)
            text=re.sub('<p>下半部背景为.*?</p>','',text)
            data=text.encode()
        yield "static/"+name,data
    for file in sorted((HERE/"web").glob("*")):
        yield "static/"+file.name,file.read_bytes()
    notices=['<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1"><style>body{padding:16px;color:#30486a;font:15px/1.55 sans-serif}pre{white-space:pre-wrap;overflow-wrap:anywhere;font-size:12px}summary{padding:12px 0}</style><a href="/data-sources.html">返回数据来源</a><h1>开源许可</h1>']
    def notice(name,data):
        notices.append('<details><summary>'+html.escape(name)+'</summary><pre>'+html.escape(data.decode('utf8',errors='replace'))+'</pre></details>')
    for name in ('leaflet-LICENSE','coordtransform-LICENSE'):
        notice(name,(www/'vendor'/name).read_bytes())
    for dependency in jackson():
        with zipfile.ZipFile(dependency) as jar:
            for item in jar.namelist():
                if item.upper().startswith(("META-INF/LICENSE","META-INF/NOTICE")) and not item.endswith('/'):
                    notice(dependency.stem+" / "+Path(item).name,jar.read(item))
    yield "static/licenses.html","".join(notices).encode("utf8")


def assemble(code):
    res=OUT/"resources.zip"
    unsigned=OUT/"unsigned.apk"
    aligned=OUT/"aligned.apk"
    run([tool("aapt2"),"compile","--dir",HERE/"res","-o",res])
    v=tuple(map(int,VERSION.split(".")))
    run([tool("aapt2"),"link","-I",PLATFORM,"--manifest",HERE/"AndroidManifest.xml",
         "--min-sdk-version",MIN,"--target-sdk-version","36","--version-name",VERSION,
         "--version-code",v[0]*1000000+v[1]*10000+v[2]*100+1,"-o",unsigned,res])
    with zipfile.ZipFile(unsigned,"a") as out,zipfile.ZipFile(code) as dex_file:
        for name in dex_file.namelist():
            if name.endswith(".dex"):out.writestr(name,dex_file.read(name),zipfile.ZIP_DEFLATED)
        for name,data in assets():
            kind=zipfile.ZIP_STORED if name.endswith((".gz",".jpg")) else zipfile.ZIP_DEFLATED
            out.writestr("assets/"+name,data,kind)
    run([tool("zipalign"),"-f","-p","4",unsigned,aligned])
    return aligned


def sign(apk,filename=NAME):
    # A per-project key, never bundled or checked in. Fail closed on a partial key pair.
    custom=os.environ.get("TRANSIT_KEYSTORE")
    key=Path(custom) if custom else HERE/".signing/transit.p12"
    alias=os.environ.get("TRANSIT_KEY_ALIAS","nanjing-transit")
    env=os.environ.copy()
    if not custom:
        key.parent.mkdir(mode=0o700,exist_ok=True)
        password=key.with_name("signing-pass")
        if key.exists()!=password.exists():
            raise RuntimeError("Restore both private signing files from backup before upgrading.")
        if not key.exists():
            secret=secrets.token_urlsafe(36)
            env["TRANSIT_SIGNING_PASS"]=secret
            keytool=JAVA_HOME/"bin"/("keytool.exe" if os.name=="nt" else "keytool")
            subprocess.run([keytool,"-genkeypair","-keystore",key,"-storetype","PKCS12",
                     "-storepass:env","TRANSIT_SIGNING_PASS","-keypass:env","TRANSIT_SIGNING_PASS",
                     "-alias",alias,"-dname","CN=NanjingTransit, OU=Android, O=NanjingTransit",
                     "-keyalg","RSA","-keysize","3072","-validity","12000"],check=True,env=env)
            with os.fdopen(os.open(password,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600),"w") as f:
                f.write(secret)
        env["TRANSIT_SIGNING_PASS"]=password.read_text().strip()
    if not env.get("TRANSIT_SIGNING_PASS"):raise RuntimeError("Set TRANSIT_SIGNING_PASS")
    dst=OUT/filename
    subprocess.run([JAVA,"-jar",SIGNER,"sign","--ks",key,"--ks-key-alias",alias,
                    "--ks-pass","env:TRANSIT_SIGNING_PASS","--v4-signing-enabled","false","--out",dst,apk],
                    check=True,env=env)
    run([JAVA,"-jar",SIGNER,"verify","--verbose","--print-certs",dst])
    run([tool("zipalign"),"-c","4",dst])
    h=hashlib.sha256(dst.read_bytes()).hexdigest()
    (OUT/(filename+".sha256")).write_text(h+"  "+filename+"\n")
    print(dst,dst.stat().st_size,h,flush=True)


def main():
    args=argparse.ArgumentParser()
    args.add_argument("--test",action="store_true",help="Run the mobile engine with a 160 MB heap")
    args.add_argument("--unsigned",action="store_true",help="Stop after aligning the unsigned package")
    options=args.parse_args()
    if not PLATFORM.exists() or not SIGNER.exists():
        sys.exit("Set ANDROID_SDK_ROOT with platform android-36 and build-tools 36.0.0")
    app=compile_app(options.test)
    apk=assemble(dex(app))
    if not options.unsigned:sign(apk)


if __name__=="__main__":
    main()
