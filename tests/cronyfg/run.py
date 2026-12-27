"""Windows host regression: py run.py NDK_DIR EDGE_VERSION_DIR [git-revision].
Requires MinGW g++ on PATH, Edge's Vulkan loader and SwiftShader ICD.
Run from repo root. Use android instead of EDGE_VERSION_DIR for ADB.
Optional baseline: revision or shader directory. FG_720P=1 tests scaled motion.
"""
import os, re, shutil, subprocess, sys
from pathlib import Path

ndk, edge = map(Path, sys.argv[1:3])
android = sys.argv[2] == 'android'
src = Path('app/src/main/cpp/winlator/vulkan_render/cronyfg')
out = Path('.tools/fgbaseline' if len(sys.argv)>3 else '.tools/fgtest')
out.mkdir(parents=True, exist_ok=True)
bin_dir = ndk / 'shader-tools/windows-x86_64'
for name in ['vulkan', 'vk_video']:
    shutil.copytree(ndk / 'toolchains/llvm/prebuilt/windows-x86_64/sysroot/usr/include' / name,
                    out / name, dirs_exist_ok=True)
for shader in sorted((src / 'shaders').glob('*.comp')):
    code = shader.read_bytes()
    if len(sys.argv)>3:
        base = Path(sys.argv[3])
        code = ((base/shader.name).read_bytes() if base.is_dir() else
                subprocess.check_output(['git', 'show', sys.argv[3]+':'+shader.as_posix()]))
    spv = out / (shader.stem+'.spv')
    subprocess.run([bin_dir/'glslc.exe','-O','-fshader-stage=compute','-', '-o',spv],input=code,check=True)
    subprocess.check_call([bin_dir/'spirv-val.exe',spv])
    name = shader.stem+'_comp'
    words = memoryview(spv.read_bytes()).cast('I')
    (out/(name+'.h')).write_text('const uint32_t '+name+'_code[]={'+','.join(map(str,words))+'};')
print('5 shaders compiled and validated', flush=True)
# Replace the Android dispatch table and logging in a temporary host copy.
chain = (src/'cronyfg_chain.cpp').read_text(encoding='utf8')
entries = sorted(set(re.findall(r'vk_\.(\w+)',chain)))
stub = 'struct VkTable {\n'+''.join(f'PFN_vk{k} {k}=vk{k};\n' for k in entries)+'};'
chain = chain.replace('#include "../VulkanRendererContext.h"',stub)
chain = chain.replace('VK_IMAGE_USAGE_SAMPLED_BIT |',
    'VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT |')
(out/'host.inc').write_text(chain,encoding='utf8')
if android:
    # Use 'android' in place of EDGE_VERSION_DIR for a single connected phone.
    compiler = ndk/'toolchains/llvm/prebuilt/windows-x86_64/bin/clang++.exe'
    adb = ndk.parents[1]/'platform-tools/adb.exe'
    exe = out/'fg'
    subprocess.check_call([compiler,'--target=aarch64-linux-android28','-std=c++17','-O2',
                           '-static-libstdc++','-DFG_720P='+os.getenv('FG_720P','0'),'-I',src,'-I',out,Path(__file__).with_name('test.cpp'),
                           '-lvulkan','-o',exe])
    remote = '/data/local/tmp/cronyfg-test-'+str(os.getpid())
    subprocess.check_call([adb,'push',exe,remote])
    try:
        subprocess.check_call([adb,'shell','chmod','700',remote])
        subprocess.check_call([adb,'shell',remote])
    finally:
        subprocess.check_call([adb,'shell','rm','-f',remote])
    sys.exit()
exe = out/'fg.exe'
subprocess.check_call(['g++','-std=c++17','-O2','-DFG_720P='+os.getenv('FG_720P','0'),'-I',src,'-I',out,Path(__file__).with_name('test.cpp'),
                       edge/'vulkan-1.dll','-o',exe])
os.environ['VK_ICD_FILENAMES'] = str(edge/'vk_swiftshader_icd.json')
os.environ['PATH'] = str(edge)+os.pathsep+os.environ['PATH']
subprocess.check_call([exe])
