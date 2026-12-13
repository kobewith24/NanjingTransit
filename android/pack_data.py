"""Build mobile data from the full desktop routing graph; never ship a desktop JVM."""
import hashlib
import os
from pathlib import Path
import shutil
import subprocess

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent
OUT = HERE / "build"
SHARED = ROOT / "src/main/java/cn/njtransit"
RES = ROOT / "src/main/resources"
DATA = OUT / "pack"
MVN = ROOT / ".cache/repository"
JAVA_HOME = Path(os.environ.get("JAVA_HOME", Path(shutil.which("javac") or "javac").resolve().parents[1]))
JAVA = JAVA_HOME / "bin" / ("java.exe" if os.name=="nt" else "java")
JAVAC = JAVA_HOME / "bin" / ("javac.exe" if os.name=="nt" else "javac")


def run(args, cwd=ROOT):
    subprocess.run(list(map(str, args)), cwd=cwd, check=True)


def jackson():
    versions = {"annotations":"2.21", "core":"2.21.4", "databind":"2.21.4"}
    return [MVN / "com/fasterxml/jackson/core" / ("jackson-"+name) / ver /
            f"jackson-{name}-{ver}.jar" for name,ver in versions.items()]


def pack():
    tool = HERE / "pack/Pack.java"
    fingerprint = hashlib.sha256()
    for source in [Path(__file__),tool,*sorted(SHARED.glob("*.java")),
                   *sorted((RES/"network").glob("*")),*sorted((RES/"static").glob("*.tsv")),
                   RES/"static/region.json"]:
        fingerprint.update(source.name.encode())
        fingerprint.update(source.read_bytes())
    marker=DATA/"checksum"
    if all(j.is_file() for j in jackson()) and marker.exists() and marker.read_text()==fingerprint.hexdigest() and all(
            (DATA/(n+".gz")).is_file() for n in ("network","shapes","foot")):
        return
    run([shutil.which("mvn") or "mvn","-B","-ntp","-DskipTests","compile"])
    # Only the two generated, build-time copies need package access to the adjacency arrays.
    work=OUT/"packer"
    work.mkdir(exist_ok=True,parents=True)
    sources=[tool]
    for name in ("LocalNetwork.java","FootGraph.java"):
        text=(SHARED/name).read_text(encoding="utf-8")
        text=text.replace("private ","").replace("import org.springframework.stereotype.Component;","").replace("@Component","")
        (work/name).write_text(text,encoding="utf-8")
        sources.append(work/name)
    cp=os.pathsep.join(map(str,[work,ROOT/"target/classes",*jackson()]))
    run([JAVAC,"-encoding","UTF-8","-proc:none","-cp",cp,"-d",work,*sources])
    run([JAVA,"-Xmx1800m","-cp",cp,"cn.njtransit.Pack",DATA])
    marker.write_text(fingerprint.hexdigest())


if __name__=="__main__":
    pack()
