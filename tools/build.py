"""Build WaveDog's main snapshot or its independent Paper integration example."""
import argparse
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from zipfile import ZipFile, ZIP_DEFLATED

ROOT = Path(__file__).resolve().parents[1]


def build(args):
    server = args.server.resolve()
    with ZipFile(server / "server.jar") as paper:
        versions = paper.read("META-INF/versions.list").decode().splitlines()
        if not any(line.split()[1] == "1.21.11" for line in versions):
            raise ValueError("Expected Paper 1.21.11 in server.jar")
        libraries = [server / "libraries" / line.split()[-1] for line in
                     paper.read("META-INF/libraries.list").decode().splitlines()]
    libraries.append(server / "versions/1.21.11/paper-1.21.11.jar")
    if args.example:
        modules = [ROOT / "examples/paper-duel"]
    elif args.difficulty:
        modules = [ROOT / "work/wavedog-difficulty", ROOT / "work/wavedog-native"]
    else:
        modules = sorted(p.parent for p in (ROOT / "work").glob("*/plugin.yml"))
    needs_javet = any(mod.name == "wavedog-native" for mod in modules)
    if needs_javet and not args.native:
        raise ValueError("Supply --native with the kit's WaveDogNativeControl.jar (Javet dependency)")
    for dep in libraries:
        if not dep.is_file():
            raise FileNotFoundError(dep)
    compiler = args.javac or shutil.which("javac")
    if not compiler:
        raise ValueError("Install JDK 21 or specify --javac")
    out = ROOT / "build"
    out.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=out) as temp:
        stage = Path(temp)
        # Expose only third-party classes to javac, never old WaveDog bytecode.
        if needs_javet:
            javet = stage / "dependencies" / "javet.jar"
            javet.parent.mkdir()
            with ZipFile(args.native) as base, ZipFile(javet, "w") as api:
                for entry in base.namelist():
                    if entry.startswith("com/caoccao/javet/") and entry.endswith(".class"):
                        api.writestr(entry, base.read(entry))
            libraries.append(javet)
        cp = os.pathsep.join(p.as_posix() for p in libraries)
        # Compile all source together so ArenaGuard can see ArenaEntry.
        classes = stage / "classes"
        classes.mkdir()
        sources = [src for mod in modules for src in sorted((mod / "src").rglob("*.java"))]
        arguments = ["--release", "21", "-proc:none", "-encoding", "UTF-8", "-classpath", cp,
                     "-d", classes.as_posix(), *(p.as_posix() for p in sources)]
        argfile = stage / "javac.args"
        argfile.write_text("\n".join('"' + a + '"' for a in arguments), encoding="utf-8")
        subprocess.run([str(compiler), "-J-Dfile.encoding=UTF-8", "@" + str(argfile)], check=True)
        for mod in modules:
            name = re.search(r"^name:\s*(\S+)", (mod / "plugin.yml").read_text(encoding="utf-8"),
                             re.MULTILINE).group(1)
            with ZipFile(stage / (name + ".jar"), "w", ZIP_DEFLATED) as jar:
                jar.writestr("META-INF/MANIFEST.MF",
                             "Manifest-Version: 1.0\r\npaperweight-mappings-namespace: mojang\r\n\r\n")
                for src in sorted((mod / "src").rglob("*.java")):
                    folder = classes / src.relative_to(mod / "src").parent
                    for compiled in [folder / (src.stem + ".class"), *folder.glob(src.stem + "$*.class")]:
                        jar.write(compiled, compiled.relative_to(classes))
                for resource in [mod / "plugin.yml", mod / "crystal-kit.json", mod / "policy-bootstrap.js",
                                 mod / "policy-manifest.json", *(mod / "policy").glob("*")]:
                    if resource.is_file():
                        jar.write(resource, resource.relative_to(mod))
                if mod.name == "wavedog-native":
                    with ZipFile(args.native) as native:
                        entries = native.namelist()
                        if "libjavet-v8-windows-x86_64.v.4.1.7.dll" not in entries:
                            raise ValueError("Expected Windows Javet V8 4.1.7 from the Axe kit")
                        for entry in entries:
                            if entry.startswith(("com/caoccao/javet/", "META-INF/LICENSE", "libjavet-")):
                                jar.writestr(entry, native.read(entry))
        for artifact in sorted(stage.glob("*.jar")):
            artifact.replace(out / artifact.name)
            print(out / artifact.name)


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--server", required=True, type=Path, help="Paper 1.21.11 folder after first startup")
    cli.add_argument("--native", type=Path, help="WaveDogNativeControl.jar from the downloaded Axe kit")
    cli.add_argument("--javac", type=Path, help="path to JDK 21 javac")
    target = cli.add_mutually_exclusive_group()
    target.add_argument("--example", action="store_true", help="build only the Paper example")
    target.add_argument("--difficulty", action="store_true", help="build the difficulty command and its native controller")
    build(cli.parse_args())
