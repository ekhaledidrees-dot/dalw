"""يجمع بايثون 3.13 المبني لأندرويد 5 بصيغة Engine.kt نفسها."""
import sys,os,re,io,lzma,struct,zipfile,subprocess,tempfile,shutil,glob
abi,host=sys.argv[1:3]; O=f'/build/old/o/{host}'; D=f'/build/old/src/dep/{host}'
STRIP='/build/ffbuild/android-ndk-r27c/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip'
DROP=re.compile(r'(^|/)(lib2to3|pydoc_data|tkinter|idlelib|ensurepip|venv|turtledemo|test|curses|dbm|__pycache__|_pyrepl|SelfTest)/|turtle\.py$|config-3\.13|\.pyi$|\.a$|lib-dynload/(_curses|readline|_dbm|_gdbm|_test|xx)|/Cryptodome/PublicKey/(ECC|_nist_ecc|_curve|_edwards|_montgomery|_point)\.py$|/Cryptodome/PublicKey/(_ec_ws|_ed25519|_ed448|_curve25519|_curve448)\.|_raw_aesni|_sysconfigdata.*\.pyc$')
files={}
def put(n,p=None,data=None):
    if DROP.search(n): return
    if data is None:
        if p.endswith('.so'):
            t=tempfile.mktemp(); subprocess.run([STRIP,p,'-o',t],check=True); data=open(t,'rb').read(); os.unlink(t)
        else: data=open(p,'rb').read()
    files[n]=data
L=f'{O}/usr/lib/python3.13'
for d,ds,fs in os.walk(L):
    for f in fs:
        p=os.path.join(d,f); r=os.path.relpath(p,L)
        if r.startswith('site-packages'): continue
        put('usr/lib/python3.13/'+r,p)
for d,ds,fs in os.walk(f'{O}/cr'):
    for f in fs: p=os.path.join(d,f); put('usr/lib/python3.13/site-packages/'+os.path.relpath(p,f'{O}/cr'),p)
z=zipfile.ZipFile(glob.glob('/build/old/src/mutagen-*.whl')[0])
for n in z.namelist():
    if n.startswith('mutagen/') or n.endswith('METADATA') : put('usr/lib/python3.13/site-packages/'+n,data=z.read(n))
put('usr/lib/libpython3.13.so',f'{O}/usr/lib/libpython3.13.so')
for n in('libssl_python.so','libcrypto_python.so','libsqlite3_python.so'): put('usr/lib/'+n,f'{D}/lib/{n}')
put('usr/lib/ossl-modules/legacy.so',f'{D}/lib/ossl-modules/legacy.so')
old=io.BytesIO(lzma.open('/build/dalw/app/src/main/jniLibs/armeabi-v7a/libpython.xz.so').read())
while True:
    k=old.read(1)
    if k!=b'F': break
    n=old.read(struct.unpack('>H',old.read(2))[0]).decode(); b=old.read(struct.unpack('>I',old.read(4))[0])
    if n.endswith('cert.pem'): files['usr/etc/tls/cert.pem']=b
assert 'usr/etc/tls/cert.pem' in files
out=io.BytesIO()
for n,b in sorted(files.items()):
    out.write(b'F'+struct.pack('>H',len(n.encode()))+n.encode()+struct.pack('>I',len(b))+b)
out.write(b'E'); raw=out.getvalue()
J=f'/build/old/jni/{abi}'; open(J+'/libpython.xz.so','wb').write(lzma.compress(raw,check=lzma.CHECK_CRC32,filters=[{"id":lzma.FILTER_LZMA2,"preset":9|lzma.PRESET_EXTREME,"dict_size":1<<23}]))
shutil.copy(f'{O}/libpython.so',J)
T=f'/build/old/t/{abi}'; shutil.rmtree(T,ignore_errors=True)
for n,b in files.items(): os.makedirs(os.path.dirname(f'{T}/{n}'),exist_ok=True); open(f'{T}/{n}','wb').write(b)
print(abi,len(files),len(raw)//1000,'KB →',os.path.getsize(J+'/libpython.xz.so')//1000,'KB')
