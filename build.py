"""独立版构建：javac 编译 + 打 jar（不含任何客户端模组依赖）。"""
import os, subprocess, shutil, sys, zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
JDK = r'C:/Users/Administrator/AppData/Roaming/.minecraft/runtime/java-runtime-epsilon/bin'
LIB = os.path.join(os.path.dirname(HERE), 'Lotus_26.2_Port', 'libs')
MC = os.path.join(LIB, 'mc-patched.jar')
MIXIN = r'F:/桌面/桌面/.minecraft/libraries/net/fabricmc/sponge-mixin/0.17.4+mixin.0.8.7/sponge-mixin-0.17.4+mixin.0.8.7.jar'
SRC = os.path.join(HERE, 'src', 'main', 'java')
RES = os.path.join(HERE, 'src', 'main', 'resources')
OUT = os.path.join(HERE, 'build', 'classes')

def main():
    if os.path.isdir(OUT):
        shutil.rmtree(OUT)
    os.makedirs(OUT, exist_ok=True)
    files = []
    for root, _d, fs in os.walk(SRC):
        files += [os.path.join(root, f) for f in fs if f.endswith('.java')]
    import glob
    jars = [MC, MIXIN]
    for pat in ('libs/deps/*.jar', 'libs/deps/fapi/*.jar', 'libs/deps/*/*.jar'):
        jars += glob.glob(os.path.join(os.path.dirname(LIB), pat))
    cp = os.pathsep.join(jars)
    args = [os.path.join(JDK, 'javac.exe'), '-encoding', 'UTF-8', '-nowarn',
            '-d', OUT, '-cp', cp] + files
    r = subprocess.run(args, capture_output=True)
    out = (r.stdout + r.stderr).decode('gbk', 'replace')
    print('javac rc=%d' % r.returncode)
    if out.strip():
        print(out[:4000])
    if r.returncode != 0:
        return 1

    jar = os.path.join(HERE, 'build', 'sanr-standalone-0.1.0.jar')
    if os.path.exists(jar):
        os.remove(jar)
    with zipfile.ZipFile(jar, 'w', zipfile.ZIP_DEFLATED) as z:
        for root, _d, fs in os.walk(OUT):
            for f in fs:
                p = os.path.join(root, f)
                z.write(p, os.path.relpath(p, OUT).replace(os.sep, '/'))
        for root, _d, fs in os.walk(RES):
            for f in fs:
                p = os.path.join(root, f)
                z.write(p, os.path.relpath(p, RES).replace(os.sep, '/'))
    with zipfile.ZipFile(jar) as z:
        print('jar 条目', len(z.infolist()), '| testzip', z.testzip())
    print('输出', jar)
    return 0

sys.exit(main())
