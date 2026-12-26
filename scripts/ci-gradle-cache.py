"""Export a portable, verified Gradle dependency cache for Fabric CI."""
from hashlib import sha256
from pathlib import Path
import os
import shutil
import tempfile
import xml.etree.ElementTree as ET


# Keep game binaries, optional integrations and their API artifacts on the runner.
EXCLUDED = {"com.mojang", "net.minecraft", "maven.modrinth", "mezz.jei", "net.mezzdev.config"}


def export_cache(source, target, verification):
    # Publish the snapshot only after every dependency has passed verification.
    target.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=target.parent) as directory:
        staged = Path(directory) / "modules-2"
        copied = stage_cache(source, staged, verification)
        staged.rename(target)
    print(f"Staged {copied} checksum-verified Gradle dependencies and their resolution metadata")


def stage_cache(source, target, verification):
    checksums = {}
    coordinates = set()
    for component in ET.parse(verification).iterfind(".//{*}component"):
        coordinate = tuple(component.attrib[k] for k in ("group", "name", "version"))
        if coordinate[0] not in EXCLUDED:
            coordinates.add(coordinate)
            for artifact in component.findall("{*}artifact"):
                checksums[(*coordinate, artifact.attrib["name"])] = {
                    entry.attrib["value"] for entry in artifact.findall("{*}sha256")
                }

    copied = 0
    for path in source.rglob("*"):
        if path.is_symlink() or not path.is_file() or path.name.endswith(".lock") or path.name == "gc.properties":
            continue
        relative = path.relative_to(source)
        folder, *parts = relative.parts
        if folder == "files-2.1" and len(parts) == 5:
            group, module, version, _, name = parts
            allowed = checksums.get((group, module, version, name))
            if not allowed:
                continue
            if sha256(path.read_bytes()).hexdigest() not in allowed:
                raise ValueError(f"Dependency checksum mismatch: {relative}")
            copied += 1
        elif folder.startswith("metadata-2."):
            if parts and parts[0] == "descriptors":
                if len(parts) != 6 or tuple(parts[1:4]) not in coordinates or path.name != "descriptor.bin":
                    continue
            elif parts not in (["module-artifact.bin"], ["module-metadata.bin"], ["resource-at-url.bin"]):
                continue
        else:
            continue
        destination = target / relative
        destination.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(path, destination)
    if not copied:
        raise ValueError(f"No verified dependencies under {source}")
    return copied


if __name__ == "__main__":
    export_cache(Path(os.environ["GRADLE_USER_HOME"]) / "caches/modules-2",
                 Path(os.environ["RUNNER_TEMP"]) / "fabric-seed/.gradle/caches/modules-2",
                 Path("gradle/verification-metadata.xml"))
