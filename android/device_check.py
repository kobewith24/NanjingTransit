"""Build a test-only instrumentation APK, distinct from the distributable app."""
import tempfile
import zipfile
from pathlib import Path
from build import run, sign, tool, JAVA, JAVAC, D8, HERE, OUT, PLATFORM

def main():
    with tempfile.TemporaryDirectory(dir=OUT,prefix="device-check-") as work:
        dest=Path(work)
        run([JAVAC,"--release","17","-encoding","UTF-8","-cp",PLATFORM,"-d",dest,HERE/"device/DeviceChecks.java"])
        run([JAVA,"-cp",D8,"com.android.tools.r8.D8","--min-api","26","--lib",PLATFORM,
             "--output",dest,*dest.rglob("*.class")])
        unsigned=dest/"unsigned.apk"
        run([tool("aapt2"),"link","--manifest",HERE/"device/manifest.xml","-I",PLATFORM,"-o",unsigned])
        with zipfile.ZipFile(unsigned,"a") as z:z.write(dest/"classes.dex","classes.dex")
        aligned=dest/"aligned.apk"
        run([tool("zipalign"),"-f","4",unsigned,aligned])
        sign(aligned,"DeviceChecks.apk")

if __name__=="__main__":
    main()
