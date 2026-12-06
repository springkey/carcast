#!/usr/bin/env python3
# 用法: python3 scripts/package.py 1.7.7
# 产出 CarCast-v<ver>-apk.zip（含 apk + INSTALL.txt）与 CarCast-src-v<ver>.zip
import sys,os,zipfile,shutil
ver=sys.argv[1]
apk=f'android/build/CarCast-v{ver}.apk'
assert os.path.exists(apk), apk
shutil.copy(apk,f'CarCast-v{ver}.apk')
install=f'''车映投屏 v{ver}
包名 com.carcast.gw   minSdk 26 / targetSdk 34

安装：手机打开 CarCast-v{ver}.apk，允许"安装未知应用"。
   若已装旧包 com.carcast.draw，请先卸载（包名不同，不会自动升级）。
使用：1) 手机连车机热点  2) App 点"开始投屏"，系统弹窗点"开始录制/共享"
      3) 车机浏览器输入 App 显示的 https://手机IP:8080，证书提示点"继续前往"
右侧工具条：填充（等比铺满，一边满、一边裁）/ 适应（完整显示）/ 旋转 90° / 全屏 / 声音开。
手机转屏后画面会自动重排，无需再点按钮。
'''
with zipfile.ZipFile(f'CarCast-v{ver}-apk.zip','w',zipfile.ZIP_DEFLATED) as z:
    z.write(f'CarCast-v{ver}.apk',f'CarCast-v{ver}.apk'); z.writestr('INSTALL.txt',install)
skip_dir={'build','out','b1','b2','b3','b4','b5','.git','node_modules'}
skip_ext={'.class','.dex','.jar','.apk','.zip','.jks','.p12'}
n=0
with zipfile.ZipFile(f'CarCast-src-v{ver}.zip','w',zipfile.ZIP_DEFLATED) as z:
    for r in ['android/src','android/res','android/assets','scripts','test','docs']:
        for dp,dn,fs in os.walk(r):
            dn[:]=[d for d in dn if d not in skip_dir]
            for f in fs:
                if os.path.splitext(f)[1].lower() in skip_ext: continue
                z.write(os.path.join(dp,f)); n+=1
    for f in ['android/AndroidManifest.xml','README.md']:
        if os.path.exists(f): z.write(f); n+=1
print(f'apk.zip={os.path.getsize(f"CarCast-v{ver}-apk.zip")}B  src.zip={os.path.getsize(f"CarCast-src-v{ver}.zip")}B  src_entries={n}')
