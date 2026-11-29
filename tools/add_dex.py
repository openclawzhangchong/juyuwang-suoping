# 把 classes.dex 塞进 aapt2 生成的 base.apk
import sys
import zipfile

src, dex, dst = sys.argv[1], sys.argv[2], sys.argv[3]
with zipfile.ZipFile(src) as zin, zipfile.ZipFile(dst, "w", zipfile.ZIP_DEFLATED) as zout:
    for item in zin.infolist():
        if item.filename == "classes.dex":
            continue
        # 保留原压缩方式（resources.arsc 必须保持 STORED 以便 zipalign 对齐）
        zout.writestr(item, zin.read(item.filename))
    zout.write(dex, "classes.dex")
print("dex-added:", dst)
