"""Export or verify the license-reviewed file repository used by Fabric CI."""
import argparse
import csv
from hashlib import sha256
from io import BytesIO
import json
import os
from pathlib import Path
import re
import shutil
import tempfile
import xml.etree.ElementTree as ET
from zipfile import ZipFile


POLICY = Path("gradle/ci-cache-allowlist.csv")
VERIFICATION = Path("gradle/verification-metadata.xml")
WRAPPER = Path("gradle/wrapper/gradle-wrapper.properties")
APACHE = "Apache-2.0"
APACHE_FILE = "licenses/Apache-2.0.txt"
APACHE_DIGEST = "b40930bbcf80744c86c46a12bc9da056641d722716c378f5659b9e555ef833e1"
MANIFEST = "manifest.json"
REPORT = "fabric-ci-cache-manifest.json"
FABRIC = "net.fabricmc.fabric-api"


def require(ok, message):
    if not ok:
        raise ValueError(message)


def load_policy(policy=POLICY, verification=VERIFICATION):
    # Gradle trust alone does not grant permission to redistribute new versions or classifiers.
    verified = {}
    for component in ET.parse(verification).iterfind(".//{*}component"):
        coordinate = ":".join(component.attrib[k] for k in ("group", "name", "version"))
        for artifact in component.findall("{*}artifact"):
            verified[coordinate, artifact.attrib["name"]] = {
                entry.attrib["value"] for entry in artifact.findall("{*}sha256")
            }

    approved = {}
    with policy.open(encoding="utf-8", newline="") as stream:
        for row in csv.DictReader(stream):
            gav = row["coordinate"]
            group, module, version = gav.split(":")
            require(gav not in approved and all(re.fullmatch(r"[A-Za-z0-9_][A-Za-z0-9_+-]*", part)
                    for part in gav.replace(":", ".").split(".")), f"Invalid or duplicate coordinate: {gav}")
            require(row["license"] in (APACHE, "MIT") and row["metadata"] in ("pom", "module"),
                    f"Unreviewed license or metadata type: {gav}")
            require(group != "net.fabricmc" and "mojang" not in gav.lower()
                    and not group.startswith(("net.minecraft", "maven.modrinth", "mezz.jei",
                                              "net.mezzdev.config", "org.lwjgl", "org.jcraft")),
                    f"Prohibited dependency: {gav}")
            stem = f"{module}-{version}"
            hashes = {f"{stem}.{row['metadata']}": row["metadata_sha256"]}
            if row["jar_sha256"]:
                hashes[stem + ".jar"] = row["jar_sha256"]
            else:
                require(row["metadata"] == "pom" and not row["license_file"] and not row["notice_file"],
                        f"Expected a standalone parent POM: {gav}")
            require(row["license"] != "MIT" or (row["license_file"] and row["jar_sha256"]),
                    f"Missing MIT notice: {gav}")
            for name, digest in hashes.items():
                require(re.fullmatch("[a-f0-9]{64}", digest) and digest in verified.get((gav, name), set()),
                        f"Unverified approval: {gav}/{name}")
            approved[gav] = dict(row, files=hashes, directory=Path(*group.split("."), module, version))
    return approved


def inspect_jar(archive, row, approved, nested=False):
    gav = row["coordinate"]
    group, module, _ = gav.split(":")
    names = archive.namelist()
    require(len(names) == len(set(names)), f"Duplicate archive entries: {gav}")
    for name in names:
        path = name.lower()
        require(not path.startswith("/") and "\\" not in path and ".." not in path.split("/")
                and not re.search(r"(^|/)(net/minecraft|com/mojang|assets/minecraft|data/minecraft|"
                                  r"mezz/jei|snownee/jade|vazkii/patchouli)/", path)
                and not path.endswith((".dll", ".dylib", ".jnilib", ".exe", ".zip", ".tiny", ".tsrg"))
                and not re.search(r"\.so(\.\d+)*$|(^|/)(minecraft[^/]*\.jar|client\.txt|server\.txt|mojangcs\.cer)$", path),
                f"Prohibited JAR entry: {gav}/{name}")

    license_path = row["license_file"]
    if license_path:
        require(license_path in names, f"Missing license: {gav}")
        text = b" ".join(archive.read(license_path).lower().split())
        if row["license"] == APACHE:
            require(b"apache license version 2.0" in text and b"end of terms and conditions" in text,
                    f"Invalid Apache license: {gav}")
        else:
            require(b"copyright" in text and b"permission is hereby granted" in text and b"as is" in text,
                    f"Invalid MIT license: {gav}")
    if row["notice_file"]:
        require(row["notice_file"] in names and archive.read(row["notice_file"]).strip(), f"Missing NOTICE: {gav}")

    # Fabric API signs its submodules inside the pinned outer JAR. Their manifests can differ from Maven's.
    embedded = {name for name in names if name.lower().endswith(".jar")}
    if not embedded:
        return []
    require(not nested and group == FABRIC and module == "fabric-api", f"Unexpected nested JAR: {gav}")
    declared = json.loads(archive.read("fabric.mod.json"))["jars"]
    require(embedded == {item["file"] for item in declared}, f"Undeclared nested JAR: {gav}")
    children = []
    for name in sorted(embedded):
        data = archive.read(name)
        with ZipFile(BytesIO(data)) as child:
            mod = json.loads(child.read("fabric.mod.json"))
            coord = f"{FABRIC}:{mod['id']}:{mod['version']}"
            require(coord in approved and name == f"META-INF/jars/{mod['id']}-{mod['version']}.jar"
                    and mod["license"] == approved[coord]["license"] == APACHE, f"Unapproved nested JAR: {name}")
            inspect_jar(child, approved[coord], approved, nested=True)
            children.append(dict(coordinate=coord, path=name, sha256=sha256(data).hexdigest(),
                                 license=APACHE, license_file=approved[coord]["license_file"]))
    return children


def checked_manifest(root, approved):
    # Rebuild the inventory from the reviewed hashes on restore, never trust a cached manifest by itself.
    permitted = {MANIFEST, APACHE_FILE}
    artifacts = []
    skipped = []
    for gav, row in approved.items():
        folder = root / "repo" / row["directory"]
        if not folder.exists():
            skipped.append(gav)
            continue
        _, module, version = gav.split(":")
        archive_path = (folder / f"{module}-{version}.jar").relative_to(root).as_posix()
        for name, digest in row["files"].items():
            file = folder / name
            relative = file.relative_to(root).as_posix()
            permitted.add(relative)
            require(file.is_file() and sha256(file.read_bytes()).hexdigest() == digest,
                    f"Missing file or checksum mismatch: {relative}")
            license_file = f"{archive_path}!/{row['license_file']}" if row["license_file"] else APACHE_FILE
            item = dict(coordinate=gav, path=relative, sha256=digest, bytes=file.stat().st_size,
                        license=row["license"], license_file=license_file)
            if file.suffix == ".jar":
                with ZipFile(file) as archive:
                    children = inspect_jar(archive, row, approved)
                    if children:
                        item["nested"] = children
                if row["notice_file"]:
                    item["notice_file"] = f"{archive_path}!/{row['notice_file']}"
            elif not row["jar_sha256"]:
                require(ET.parse(file).findtext("{*}packaging") == "pom", f"Not a parent or BOM: {gav}")
            artifacts.append(item)
    require(any(a["path"].endswith(".jar") for a in artifacts), "No complete approved packages")
    require((root / APACHE_FILE).is_file() and sha256((root / APACHE_FILE).read_bytes()).hexdigest() == APACHE_DIGEST,
            "Missing or invalid shared Apache license")
    for path in root.rglob("*"):
        require(not path.is_symlink() and (path.is_dir() or path.relative_to(root).as_posix() in permitted),
                f"Unexpected cache entry: {path}")
    wrapper = dict(line.split("=", 1) for line in WRAPPER.read_text(encoding="utf-8").splitlines()
                   if line.startswith(("distributionUrl=", "distributionSha256Sum=")))
    return dict(schema=1, artifacts=artifacts, missing_coordinates=skipped,
                wrapper=dict(url=wrapper["distributionUrl"].replace("\\:", ":"),
                             expected_sha256=wrapper["distributionSha256Sum"]),
                shared_license=dict(path=APACHE_FILE, sha256=APACHE_DIGEST))


def stage_package(source, staged, row):
    # Gradle sticks to the repository that supplied the metadata, so skip incomplete coordinates as a unit.
    gav = row["coordinate"]
    folder = source.joinpath(*gav.split(":"))
    package = []
    for name in row["files"]:
        matches = list(folder.glob(f"*/{name}"))
        if not matches:
            return
        require(len(matches) == 1 and matches[0].is_file() and matches[0].resolve() == matches[0].absolute(),
                f"Ambiguous or linked artifact: {gav}/{name}")
        package.append(matches[0])

    destination = staged / "repo" / row["directory"]
    destination.mkdir(parents=True)
    for path in package:
        shutil.copyfile(path, destination / path.name)

    # The reviewed Fabric modules carry the same full license needed by JARs with only a POM reference.
    shared = staged / APACHE_FILE
    if gav.startswith(FABRIC + ":") and row["jar_sha256"] and not shared.exists():
        jar = destination / next(name for name in row["files"] if name.endswith(".jar"))
        require(sha256(jar.read_bytes()).hexdigest() == row["jar_sha256"], f"Checksum mismatch: {gav}")
        with ZipFile(jar) as archive:
            text = archive.read(row["license_file"])
        require(sha256(text).hexdigest() == APACHE_DIGEST, f"Unexpected shared license: {gav}")
        shared.parent.mkdir(parents=True)
        shared.write_bytes(text)


def export_cache(source, target, approved):
    target.parent.mkdir(parents=True, exist_ok=True)
    require(not target.exists(), "Cache destination must be fresh")
    with tempfile.TemporaryDirectory(dir=target.parent) as temp:
        staged = Path(temp) / "caches"
        for row in approved.values():
            stage_package(source, staged, row)
        manifest = checked_manifest(staged, approved)
        (staged / MANIFEST).write_text(json.dumps(manifest, indent=2, sort_keys=True) + "\n", encoding="utf-8")
        staged.rename(target)
        return manifest


def verify_cache(root, approved):
    manifest = checked_manifest(root, approved)
    require(json.loads((root / MANIFEST).read_bytes()) == manifest, "Cache manifest mismatch")
    return manifest


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--verify", action="store_true", help="verify a restored cache before Gradle can use it")
    args = parser.parse_args()
    temp = Path(os.environ["RUNNER_TEMP"])
    target = temp / "fabric-seed/.gradle/caches"
    approved = load_policy()
    if args.verify:
        manifest = verify_cache(target, approved)
    else:
        source = Path(os.environ["GRADLE_USER_HOME"]) / "caches/modules-2/files-2.1"
        manifest = export_cache(source, target, approved)
    # Publish only freshly verified metadata, never a directory of cached binaries.
    (temp / REPORT).write_text(json.dumps(manifest, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    print(f"Verified {len(manifest['artifacts'])} cache files, {len(manifest['missing_coordinates'])} coordinates absent")


if __name__ == "__main__":
    main()
