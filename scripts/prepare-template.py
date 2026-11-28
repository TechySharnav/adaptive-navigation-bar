#!/usr/bin/env python3
"""Apply this repository's source to a clean Morphe template checkout."""
from pathlib import Path
import os
import re
import shutil
import sys

root = Path(__file__).resolve().parents[1]
template = Path(sys.argv[1]).resolve()
if not (template / "settings.gradle.kts").is_file():
    raise SystemExit("Expected a clean checkout of MorpheApp/morphe-patches-template")
# Own the bundle version independently of the downloaded template.
version = (root / "VERSION").read_text().strip()
if not re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", version):
    raise SystemExit(f"Invalid patch version: {version}")
properties = template / "gradle.properties"
if not properties.is_file():
    raise SystemExit("Missing template gradle.properties")
updated, count = re.subn(r"(?m)^[ \t]*version[ \t]*=[^\r\n]*$", f"version = {version}", properties.read_text())
if count != 1:
    raise SystemExit("Template version property missing or duplicated")
properties.write_text(updated)
print(f"Patch bundle version: {version}")

# Remove sample application patches and extensions only from the disposable
# checked-out template, retaining its patch-list generation utilities.
patch_root = template / "patches/src/main/kotlin"
extension_root = template / "extensions/extension/src/main/java"
if not patch_root.is_dir() or not extension_root.is_dir():
    raise SystemExit("Template source paths changed; review the template ref.")
for src in patch_root.rglob("*.kt"):
    if "util" not in src.relative_to(patch_root).parts:
        src.unlink()
for src in extension_root.rglob("*"):
    if src.is_file() and src.suffix in (".java", ".kt"):
        src.unlink()
shutil.copytree(root / "overlay", template, dirs_exist_ok=True)
gradle = template / "patches/build.gradle.kts"
metadata = gradle.read_text()
repo = os.environ.get("GITHUB_REPOSITORY", "YOUR_USERNAME/adaptive-navigation-bar")
for old, new in {
    'group = "app.template"': 'group = "io.github.sharnavm.adaptivebars"',
    '"UserXYZ Patches"': '"Adaptive Navigation Bar"',
    '"Patches for apps I like"': '"Adaptive navigation bar blur for Android 12 and 13"',
    '"git@github.com:UserXYZ/morphe-patches.git"': f'"https://github.com/{repo}"',
    '"Awesome dev"': f'"{repo.split("/")[0]}"',
}.items():
    if old not in metadata:
        raise SystemExit(f"Template metadata changed: {old}")
    metadata = metadata.replace(old, new, 1)
gradle.write_text(metadata)

rules = template / "extensions/proguard-rules.pro"
if not rules.is_file():
    raise SystemExit("Missing template ProGuard rules")
with rules.open("a") as fh:
    fh.write("\n# Injected entry points are invoked by smali, not visible to R8.\n"
             "-keep class io.github.sharnavm.adaptivebars.** { *; }\n")
print("Prepared template with independent adaptive-navigation-bar patch.")
