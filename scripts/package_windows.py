"""为 Windows x64 生成工具 ZIP、版本清单和 SHA-256，不执行上传。"""
import argparse
from hashlib import sha256
from importlib.metadata import distribution
import os
from pathlib import Path
import platform
import re
import subprocess
import sys
from tempfile import TemporaryDirectory
from zipfile import ZipFile, ZIP_DEFLATED

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "dist"
APPS = {
    "font-tool": ("apps/font-tool", "EDCBook_FontTool", "main.py", ["freetype-py"]),
    "caster": ("apps/caster", "EDCBook_Caster", "main.py",
               ["mss", "numpy", "Pillow", "pynput", "six", "websockets"]),
    "gray16": ("tools/gray16", "Gray16", "gray16.py", ["Pillow"]),
}


def include_notices(z, tool, packages):
    notices = ["OpenSSL-3.5.5.txt", "libffi-3.4.6.txt"]
    if tool != "gray16":
        notices.extend(["Tcl.txt", "Tk.txt"])
    if tool == "font-tool":
        notices.append("FreeType-FTL.txt")
    for file in notices:
        z.write(ROOT / "LICENSES" / file, "LICENSES/" + file)
    z.write(Path(sys.base_prefix) / "LICENSE.txt", "LICENSES/Python.txt")
    versions = [f"Python {platform.python_version()}"]
    for package in ["PyInstaller", *packages]:
        info = distribution(package)
        versions.append(f"{package} {info.version}")
        copied = 0
        for entry in info.files or ():
            if entry.parts[0].endswith(".dist-info") and (
                    entry.parts[1] == "licenses" or entry.name.lower().startswith(("license", "copying", "notice"))):
                dest = "/".join(entry.parts[2:] if entry.parts[1] == "licenses" else entry.parts[1:])
                z.write(entry.locate(), f"LICENSES/{package}/{dest}")
                copied += 1
            # 随包保留 pynput 的未修改源码，方便替换后从仓库重新构建。
            if package == "pynput" and entry.parts[0] == "pynput" and entry.suffix == ".py":
                z.write(entry.locate(), f"source/{entry.as_posix()}")
        if not copied:
            raise RuntimeError(f"未找到 {package} 许可文件")
    z.writestr("VERSIONS.txt", "\n".join(versions) + "\n")


def build_env():
    env = os.environ.copy()
    windows = Path(os.environ["SystemRoot"])
    # 防止 PyInstaller 的 ctypes 扫描把 PATH 上 JDK 等软件的 DLL 一起打包。
    env["PATH"] = os.pathsep.join(map(str, (Path(sys.executable).parent, Path(sys.base_prefix),
                                          windows / "System32", windows)))
    env.pop("PYTHONPATH", None)
    env["PYTHONNOUSERSITE"] = "1"
    return env


def build(tool):
    if sys.platform != "win32" or sys.maxsize <= 2**32 or platform.machine().lower() not in ("amd64", "x86_64"):
        raise SystemExit("此打包入口需要 Windows x64 和 64 位 Python。")
    from PyInstaller.archive.readers import CArchiveReader
    directory, product, entry, packages = APPS[tool]
    app = ROOT / directory
    source = app / ("edb_bin.py" if tool == "font-tool" else entry)
    version = re.search(r'^VERSION = "(\d+\.\d+\.\d+)"$', source.read_text(encoding="utf-8"), re.M)[1]
    name = f"{product}_{version}"
    options = ["--console"] if tool == "gray16" else ["--windowed"]
    if tool == "font-tool":
        options += ["--collect-binaries", "freetype"]
    if tool == "gray16":
        # Pillow 可以选用 NumPy，Gray16 只使用 Pillow 自带的像素接口。
        options += ["--exclude-module", "numpy"]
    if tool == "caster":
        for backend in ("pynput.mouse._win32", "pynput.keyboard._win32", "pynput._util.win32"):
            options += ["--hidden-import", backend]
    OUT.mkdir(exist_ok=True)
    parts = (*map(int, version.split(".")), 0)
    with TemporaryDirectory(dir=OUT) as tmp:
        work = Path(tmp)
        meta = work / "version.txt"
        meta.write_text(f"""VSVersionInfo(
          ffi=FixedFileInfo(filevers={parts}, prodvers={parts}, mask=63, flags=0, OS=262148, fileType=1, subtype=0, date=(0,0)),
          kids=[StringFileInfo([StringTable('040904B0', [
              StringStruct('FileDescription', '{product}'),
              StringStruct('CompanyName', 'EDCBook'),
              StringStruct('FileVersion', '{version}'),
              StringStruct('ProductName', '{product}'),
              StringStruct('ProductVersion', '{version}')])]),
              VarFileInfo([VarStruct('Translation', [1033,1200])])])""", encoding="utf-8")
        subprocess.run([sys.executable, "-m", "PyInstaller", "--onefile", *options, "--noupx",
                        "--name", name, "--version-file", str(meta),
                        "--specpath", str(work), "--workpath", str(work / "build"),
                        "--distpath", str(work), str(app / entry)], cwd=ROOT, check=True,
                       timeout=1200, env=build_env())
        exe = work / (name + ".exe")
        bundled = {item.replace("\\", "/").lower() for item in CArchiveReader(str(exe)).toc}
        if "freetype.dll" in bundled or (tool == "font-tool" and "freetype/libfreetype.dll" not in bundled):
            raise RuntimeError("请检查 FreeType DLL 来源")
        if tool == "gray16" and any(name.startswith(("numpy/", "numpy.libs/")) for name in bundled):
            raise RuntimeError("Gray16 不应携带 NumPy")
        subprocess.run([exe, "--self-test" if tool == "caster" else "--version"],
                       cwd=work, env=build_env(), check=True, timeout=60)
        archive = work / (name + "_windows-x64.zip")
        with ZipFile(archive, "w", compression=ZIP_DEFLATED) as z:
            z.write(exe, exe.name)
            z.write(ROOT / "LICENSE", "LICENSE")
            z.write(app / "README.md", "README.md")
            if tool == "font-tool":
                z.write(app / "FORMAT.md", "FORMAT.md")
                z.write(app / "NOTICE.txt", "NOTICE.txt")
            include_notices(z, tool, packages)
        sums = []
        for artifact in (exe, archive):
            digest = sha256(artifact.read_bytes()).hexdigest()
            artifact.replace(OUT / artifact.name)
            sums.append(f"{digest}  {artifact.name}\n")
        (OUT / (name + "_SHA256SUMS.txt")).write_text("".join(sums), encoding="ascii", newline="\n")
        print("".join(sums), end="")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--tool", choices=APPS)
    selection = parser.parse_args().tool
    for target in ([selection] if selection else APPS):
        build(target)
