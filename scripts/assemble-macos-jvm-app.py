#!/usr/bin/env python3
"""Assemble a macOS JVM .app bundle on Linux from ProGuard JARs, cross-jlink JRE, and jpackageapplauncher."""

from __future__ import annotations

import argparse
import hashlib
import io
import os
import plistlib
import shutil
import stat
import struct
import subprocess
import sys
import zipfile
from pathlib import Path
from xml.sax.saxutils import escape as xml_escape

DEFAULT_MODULES = (
    "java.base",
    "java.desktop",
    "java.logging",
    "jdk.crypto.ec",
    "jdk.unsupported",
    "java.sql",
)

CPU_TYPE_NAMES = {
    0x0100000C: "arm64",
    0x01000007: "x64",
}

SKIKO_NATIVE_EXTENSIONS = (".dylib", ".so", ".dll", ".sha256")


def fail(message: str) -> None:
    print(f"ERROR: {message}", file=sys.stderr)
    sys.exit(1)


def read_macho_arches(path: Path) -> set[str]:
    """Return the Mach-O architecture set ('arm64', 'x64') for a thin or fat binary."""
    raw = path.read_bytes()
    if len(raw) < 8:
        fail(f"{path}: file too small to be a Mach-O binary ({len(raw)} bytes)")

    magic = raw[:4]
    if magic == b"\xcf\xfa\xed\xfe":
        cputype = struct.unpack("<I", raw[4:8])[0]
        return {CPU_TYPE_NAMES.get(cputype, f"0x{cputype:08x}")}
    if magic == b"\xfe\xed\xfa\xcf":
        cputype = struct.unpack(">I", raw[4:8])[0]
        return {CPU_TYPE_NAMES.get(cputype, f"0x{cputype:08x}")}
    if magic == b"\xca\xfe\xba\xbe":
        nfat = struct.unpack(">I", raw[4:8])[0]
        if nfat == 0 or nfat >= 64:
            fail(f"{path}: invalid fat Mach-O slice count {nfat}")
        arches: set[str] = set()
        for idx in range(nfat):
            offset = 8 + idx * 20
            cputype = struct.unpack(">I", raw[offset : offset + 4])[0]
            arches.add(CPU_TYPE_NAMES.get(cputype, f"0x{cputype:08x}"))
        return arches
    fail(f"{path}: unrecognized Mach-O magic {magic.hex()}")
    return set()


def assert_macho_arch(path: Path, expected_arch: str) -> None:
    arches = read_macho_arches(path)
    if expected_arch not in arches:
        fail(f"{path}: expected Mach-O arch {expected_arch}, found {sorted(arches)}")


def is_skiko_awt_runtime_jar(jar_path: Path) -> bool:
    name = jar_path.name
    return name.endswith(".jar") and name.startswith("skiko-") and "-awt-runtime" in name


def is_skiko_native_entry(entry_name: str) -> bool:
    base = Path(entry_name).name
    if base == "icudtl.dat":
        return True
    return base.endswith(SKIKO_NATIVE_EXTENSIONS) and (
        base.startswith("libskiko-") or base.startswith("skiko-")
    )


def extract_jpackage_launcher(macos_jdk_home: Path, dest_launcher: Path, expected_arch: str) -> None:
    jmod_path = macos_jdk_home / "jmods" / "jdk.jpackage.jmod"
    if not jmod_path.is_file():
        fail(f"Missing jdk.jpackage.jmod at {jmod_path}")

    raw = jmod_path.read_bytes()
    if len(raw) < 4 or raw[:2] != b"JM":
        fail(f"{jmod_path}: invalid JMOD header {raw[:4]!r}")

    target_entry = "classes/jdk/jpackage/internal/resources/jpackageapplauncher"
    with zipfile.ZipFile(io.BytesIO(raw[4:])) as zf:
        if target_entry not in zf.namelist():
            fail(f"{jmod_path}: missing entry {target_entry}")
        launcher_bytes = zf.read(target_entry)

    dest_launcher.parent.mkdir(parents=True, exist_ok=True)
    dest_launcher.write_bytes(launcher_bytes)
    os.chmod(dest_launcher, 0o755)
    assert_macho_arch(dest_launcher, expected_arch)


def build_runtime_bundle(
    *,
    jlink_bin: str,
    macos_jdk_home: Path,
    modules: list[str],
    runtime_dir: Path,
    app_name: str,
    bundle_id: str,
    version: str,
    expected_arch: str,
) -> str:
    jmods_dir = macos_jdk_home / "jmods"
    if not (jmods_dir / "java.base.jmod").is_file():
        fail(f"Missing java.base.jmod under {jmods_dir}")

    version_proc = subprocess.run(
        [jlink_bin, "--version"],
        check=True,
        capture_output=True,
        text=True,
    )
    jdk_version = version_proc.stdout.strip() or "25"

    runtime_home = runtime_dir / "Contents" / "Home"
    runtime_home.parent.mkdir(parents=True, exist_ok=True)
    cmd = [
        jlink_bin,
        "--module-path",
        str(jmods_dir),
        "--add-modules",
        ",".join(modules),
        "--strip-debug",
        "--no-header-files",
        "--no-man-pages",
        "--strip-native-commands",
        "--output",
        str(runtime_home),
    ]
    print("Running:", " ".join(cmd))
    subprocess.run(cmd, check=True)

    src_libjli = runtime_home / "lib" / "libjli.dylib"
    if not src_libjli.is_file():
        fail(f"jlink output missing {src_libjli}")

    dst_libjli = runtime_dir / "Contents" / "MacOS" / "libjli.dylib"
    dst_libjli.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(src_libjli, dst_libjli)
    os.chmod(dst_libjli, 0o755)
    assert_macho_arch(dst_libjli, expected_arch)

    runtime_plist = runtime_dir / "Contents" / "Info.plist"
    runtime_plist.write_text(
        f"""<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "https://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
        <key>CFBundleDevelopmentRegion</key>
        <string>English</string>
        <key>CFBundleExecutable</key>
        <string>libjli.dylib</string>
        <key>CFBundleIdentifier</key>
        <string>{xml_escape(bundle_id)}</string>
        <key>CFBundleInfoDictionaryVersion</key>
        <string>7.0</string>
        <key>CFBundleName</key>
        <string>{xml_escape(app_name)}</string>
        <key>CFBundlePackageType</key>
        <string>BNDL</string>
        <key>CFBundleShortVersionString</key>
        <string>{xml_escape(version)}</string>
        <key>CFBundleSignature</key>
        <string>????</string>
        <key>CFBundleVersion</key>
        <string>{xml_escape(version)}</string>
</dict>
</plist>
""",
        encoding="utf-8",
    )
    return jdk_version


def copy_jars_and_extract_skiko(
    *,
    proguard_dir: Path,
    app_dir: Path,
    main_jar_name: str,
    expected_arch: str,
) -> list[str]:
    if not proguard_dir.is_dir():
        fail(f"ProGuard output directory not found: {proguard_dir}")

    jars = sorted(p for p in proguard_dir.iterdir() if p.is_file() and p.suffix == ".jar")
    if not jars:
        fail(f"No JAR files found in {proguard_dir}")

    jar_names = {p.name for p in jars}
    if main_jar_name not in jar_names:
        fail(f"Main JAR {main_jar_name!r} not found in {proguard_dir}")

    if not any(name.startswith("podaura-release-marker") for name in jar_names):
        fail(f"Missing podaura-release-marker*.jar in {proguard_dir}")

    expected_mediamp_prefix = f"mediamp-mpv-runtime-macos-{expected_arch}-"
    mediamp_runtime_jars = [name for name in jar_names if name.startswith("mediamp-mpv-runtime-")]
    if not any(name.startswith(expected_mediamp_prefix) for name in mediamp_runtime_jars):
        fail(
            f"Missing {expected_mediamp_prefix}*.jar in {proguard_dir} "
            f"(found: {sorted(mediamp_runtime_jars)})"
        )
    unexpected_mediamp = [
        name for name in mediamp_runtime_jars if not name.startswith(expected_mediamp_prefix)
    ]
    if unexpected_mediamp:
        fail(
            f"Unexpected non-target mediamp runtime JAR(s) in {proguard_dir}: "
            f"{sorted(unexpected_mediamp)}"
        )

    skiko_dylib_name = f"libskiko-macos-{expected_arch}.dylib"
    skiko_sha_name = f"{skiko_dylib_name}.sha256"
    extracted_skiko_dylib = False
    extracted_skiko_sha = False

    copied_jars: list[str] = []
    for jar_path in jars:
        dst_jar = app_dir / jar_path.name
        if is_skiko_awt_runtime_jar(jar_path):
            with (
                zipfile.ZipFile(jar_path, "r") as zin,
                zipfile.ZipFile(dst_jar, "w", compression=zipfile.ZIP_DEFLATED) as zout,
            ):
                for info in zin.infolist():
                    base = Path(info.filename).name
                    if base == skiko_dylib_name:
                        data = zin.read(info.filename)
                        out_dylib = app_dir / skiko_dylib_name
                        out_dylib.write_bytes(data)
                        os.chmod(out_dylib, 0o755)
                        extracted_skiko_dylib = True
                        continue
                    if base == skiko_sha_name:
                        data = zin.read(info.filename)
                        (app_dir / skiko_sha_name).write_bytes(data)
                        extracted_skiko_sha = True
                        continue
                    if is_skiko_native_entry(info.filename):
                        continue
                    zout.writestr(info, zin.read(info.filename))
        else:
            shutil.copy2(jar_path, dst_jar)
        copied_jars.append(jar_path.name)

    if not extracted_skiko_dylib or not extracted_skiko_sha:
        fail(
            f"Failed to extract {skiko_dylib_name} and {skiko_sha_name} from Skiko runtime JARs in "
            f"{proguard_dir}"
        )

    dylib_path = app_dir / skiko_dylib_name
    assert_macho_arch(dylib_path, expected_arch)
    expected_sha = (app_dir / skiko_sha_name).read_text(encoding="utf-8").strip().lower()
    actual_sha = hashlib.sha256(dylib_path.read_bytes()).hexdigest().lower()
    if expected_sha != actual_sha:
        fail(
            f"{skiko_dylib_name} SHA-256 mismatch: expected {expected_sha}, got {actual_sha}"
        )

    return copied_jars


def write_cfg_and_metadata(
    *,
    app_dir: Path,
    app_name: str,
    main_jar_name: str,
    main_class: str,
    version: str,
    jdk_version: str,
    copied_jars: list[str],
) -> None:
    other_jars = [name for name in copied_jars if name != main_jar_name]
    cfg_lines = [
        "[Application]",
        f"app.classpath=$APPDIR/{main_jar_name}",
        f"app.mainclass={main_class}",
        *(f"app.classpath=$APPDIR/{name}" for name in other_jars),
        "",
        "[JavaOptions]",
        f"java-options=-Djpackage.app-version={version}",
        "java-options=-Dcompose.application.resources.dir=$APPDIR/resources",
        "java-options=-Dcompose.application.configure.swing.globals=true",
        "java-options=--add-exports=java.desktop/com.apple.eawt.event=ALL-UNNAMED",
        "java-options=-Dskiko.library.path=$APPDIR",
        f"java-options=-Xdock:name={app_name}",
        "",
    ]
    (app_dir / f"{app_name}.cfg").write_text("\n".join(cfg_lines), encoding="utf-8")

    (app_dir / ".jpackage.xml").write_text(
        f"""<?xml version="1.0" ?>
<jpackage-state version="{xml_escape(jdk_version)}" platform="macOS">
  <app-version>{xml_escape(version)}</app-version>
  <main-launcher>{xml_escape(app_name)}</main-launcher>
  <main-class>{xml_escape(main_class)}</main-class>
  <app-store>false</app-store>
  <signed>false</signed>
</jpackage-state>
""",
        encoding="utf-8",
    )


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--arch", required=True, choices=("arm64", "x64"))
    parser.add_argument("--app-name", default="PodAura")
    parser.add_argument("--bundle-id", default="com.skyd.podaura")
    parser.add_argument("--version", required=True)
    parser.add_argument("--main-class", default="com.skyd.podaura.app.MainKt")
    parser.add_argument("--main-jar", default="platform-jvm.jar")
    parser.add_argument("--proguard-dir", required=True, type=Path)
    parser.add_argument("--info-plist", required=True, type=Path)
    parser.add_argument("--icon", required=True, type=Path)
    parser.add_argument("--app-resources-dir", required=True, type=Path)
    parser.add_argument("--macos-jdk-home", required=True, type=Path)
    parser.add_argument("--jlink", default="")
    parser.add_argument("--modules", default=",".join(DEFAULT_MODULES))
    parser.add_argument("--output-app", required=True, type=Path)
    return parser.parse_args()


def main() -> None:
    args = parse_args()

    jlink_bin = args.jlink
    if not jlink_bin:
        java_home = os.environ.get("JAVA_HOME", "")
        candidate = Path(java_home) / "bin" / "jlink" if java_home else None
        if candidate and candidate.is_file():
            jlink_bin = str(candidate)
        else:
            found = shutil.which("jlink")
            if not found:
                fail("jlink not found on PATH and JAVA_HOME is not set")
            jlink_bin = found

    if not args.info_plist.is_file():
        fail(f"Info.plist not found: {args.info_plist}")
    plist_data = plistlib.loads(args.info_plist.read_bytes())
    if plist_data.get("CFBundleExecutable") != args.app_name:
        fail(
            f"Info.plist CFBundleExecutable={plist_data.get('CFBundleExecutable')!r} "
            f"does not match --app-name={args.app_name!r}"
        )
    if plist_data.get("CFBundleIdentifier") != args.bundle_id:
        fail(
            f"Info.plist CFBundleIdentifier={plist_data.get('CFBundleIdentifier')!r} "
            f"does not match --bundle-id={args.bundle_id!r}"
        )

    if not args.icon.is_file():
        fail(f"Icon file not found: {args.icon}")

    shim_src = args.app_resources_dir / "libpodaura_media_player.dylib"
    if not shim_src.is_file():
        fail(f"Missing macOS media shim at {shim_src}")
    assert_macho_arch(shim_src, args.arch)

    output_app = args.output_app.resolve()
    if output_app.exists():
        shutil.rmtree(output_app)

    contents_dir = output_app / "Contents"
    macos_dir = contents_dir / "MacOS"
    resources_dir = contents_dir / "Resources"
    app_dir = contents_dir / "app"
    app_resources_dst = app_dir / "resources"
    runtime_dir = contents_dir / "runtime"

    for directory in (macos_dir, resources_dir, app_dir):
        directory.mkdir(parents=True, exist_ok=True)

    # 1. Official macOS jpackageapplauncher Mach-O executable
    launcher_path = macos_dir / args.app_name
    extract_jpackage_launcher(args.macos_jdk_home, launcher_path, args.arch)

    # 2. Cross-linked macOS JRE runtime bundle
    modules = [m.strip() for m in args.modules.split(",") if m.strip()]
    jdk_version = build_runtime_bundle(
        jlink_bin=jlink_bin,
        macos_jdk_home=args.macos_jdk_home,
        modules=modules,
        runtime_dir=runtime_dir,
        app_name=args.app_name,
        bundle_id=args.bundle_id,
        version=args.version,
        expected_arch=args.arch,
    )

    # 3. ProGuarded JARs + extracted target Skiko native dylib
    copied_jars = copy_jars_and_extract_skiko(
        proguard_dir=args.proguard_dir,
        app_dir=app_dir,
        main_jar_name=args.main_jar,
        expected_arch=args.arch,
    )

    # 4. Compose application resources (including libpodaura_media_player.dylib)
    shutil.copytree(args.app_resources_dir, app_resources_dst)
    shim_dst = app_resources_dst / "libpodaura_media_player.dylib"
    os.chmod(shim_dst, stat.S_IMODE(shim_dst.stat().st_mode) | 0o111)
    assert_macho_arch(shim_dst, args.arch)

    # 5. Launcher cfg + metadata + outer bundle files
    write_cfg_and_metadata(
        app_dir=app_dir,
        app_name=args.app_name,
        main_jar_name=args.main_jar,
        main_class=args.main_class,
        version=args.version,
        jdk_version=jdk_version,
        copied_jars=copied_jars,
    )
    shutil.copy2(args.info_plist, contents_dir / "Info.plist")
    (contents_dir / "PkgInfo").write_bytes(b"APPL????")
    shutil.copy2(args.icon, resources_dir / f"{args.app_name}.icns")

    total_bytes = sum(
        p.stat().st_size for p in output_app.rglob("*") if p.is_file() and not p.is_symlink()
    )
    print(
        f"Assembled {output_app} (arch={args.arch}, jars={len(copied_jars)}, "
        f"size={total_bytes / 1048576:.2f} MiB)"
    )


if __name__ == "__main__":
    main()
