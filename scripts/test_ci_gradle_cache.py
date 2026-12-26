"""Exercise the CI allowlist with real archive bytes and a disposable Gradle home."""
import csv
from hashlib import sha256
import importlib.util
from io import BytesIO
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET
from zipfile import ZipFile


spec = importlib.util.spec_from_file_location("ci_cache", Path(__file__).with_name("ci-gradle-cache.py"))
cache = importlib.util.module_from_spec(spec)
spec.loader.exec_module(cache)
API = f"{cache.FABRIC}:fabric-api:1"
CHILD = f"{cache.FABRIC}:fabric-child:1"
LICENSE = b"Apache License Version 2.0 ... END OF TERMS AND CONDITIONS"


def jar(entries):
    data = BytesIO()
    with ZipFile(data, "w") as archive:
        for name, content in entries.items():
            archive.writestr(name, content)
    return data.getvalue()


class GradleCacheTest(unittest.TestCase):
    def setUp(self):
        root = Path(self.enterContext(tempfile.TemporaryDirectory())).resolve()
        self.root = root
        self.source = root / "live/caches/modules-2/files-2.1"
        self.target = root / "seed/caches"
        self.policy = root / "allowlist.csv"
        self.verification = root / "verification.xml"
        self.components = ET.Element("components", xmlns="https://schema.gradle.org/dependency-verification")
        self.rows = []
        self.enterContext(patch.object(cache, "APACHE_DIGEST", sha256(LICENSE).hexdigest()))
        self.approve(API, {"LICENSE-fabric-api": LICENSE}, "LICENSE-fabric-api")

    def write(self, relative, data):
        p = self.source / relative
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_bytes(data)
        return p

    def approve(self, coordinate, contents, license_file="", notice="", license_id=cache.APACHE):
        group, module, version = coordinate.split(":")
        node = ET.SubElement(self.components, "component", group=group, name=module, version=version)
        hashes = []
        for suffix, data in [("pom", b"<project/>"), ("jar", jar(contents))]:
            name = f"{module}-{version}.{suffix}"
            path = self.write(f"{group}/{module}/{version}/hash/{name}", data)
            hashes.append(sha256(data).hexdigest())
            ET.SubElement(ET.SubElement(node, "artifact", name=name), "sha256", value=hashes[-1])
        self.rows.append([coordinate, license_id, license_file, notice, "pom", *hashes])
        return path

    def rules(self):
        with self.policy.open("w", newline="", encoding="utf-8") as stream:
            rows = csv.writer(stream)
            rows.writerow("coordinate,license,license_file,notice_file,metadata,metadata_sha256,jar_sha256".split(","))
            rows.writerows(self.rows)
        ET.ElementTree(self.components).write(self.verification)
        return cache.load_policy(self.policy, self.verification)

    def export(self):
        return cache.export_cache(self.source, self.target, self.rules())

    def test_real_policy_matches_gradle_and_avoids_restricted_dependencies(self):
        approved = cache.load_policy()
        self.assertIn("com.google.code.gson:gson:2.14.0", approved)
        self.assertIn("org.ow2:ow2:1.5.1", approved)
        for gav in approved:
            self.assertFalse(gav.startswith(("org.lwjgl:", "org.jcraft:", "com.mojang:", "net.minecraft:",
                                             "maven.modrinth:", "net.fabricmc:", "mezz.jei:", "net.mezzdev.config:")))
            self.assertNotIn("mojang", gav.lower())

    def test_export_is_exact_and_does_not_modify_wrapper(self):
        wrapper = self.target.parent / "wrapper/dists/sentinel"
        wrapper.parent.mkdir(parents=True)
        wrapper.write_bytes(b"sentinel")
        for gav in ("org.unknown:mod:1", "com.mojang:authlib:1", "net.minecraft:minecraft-merged:26.2",
                    "maven.modrinth:jade:1", "maven.modrinth:patchouli:1", "mezz.jei:jei:1",
                    "org.lwjgl:lwjgl-freetype:3-mojang-1", "org.lwjgl:lwjgl-openal:1", "org.jcraft:jorbis:1",
                    f"{cache.FABRIC}:fabric-api:2"):
            self.approve(gav, {})
            self.rows.pop()  # still present in Gradle verification metadata
        for path in (f"{cache.FABRIC}/fabric-api/1/hash/fabric-api-1-natives-linux.jar",
                     "../modules-2.lock", "../metadata-2.107/module-metadata.bin",
                     "../metadata-2.107/descriptors/net.minecraft/example/1/hash/descriptor.bin",
                     "../../fabric-loom/minecraft-client.jar", "../../build-cache-1/result"):
            self.write(path, b"unapproved")
        inventory = self.export()
        files = {p.relative_to(self.target).as_posix() for p in self.target.rglob("*") if p.is_file()}
        prefix = "repo/net/fabricmc/fabric-api/fabric-api/1/fabric-api-1."
        self.assertEqual(files, {cache.MANIFEST, cache.APACHE_FILE, prefix + "jar", prefix + "pom"})
        self.assertEqual(wrapper.read_bytes(), b"sentinel")
        self.assertEqual(cache.verify_cache(self.target, self.rules()), inventory)
        for item in inventory["artifacts"]:
            self.assertEqual(item["coordinate"], API)
            self.assertEqual(item["sha256"], sha256((self.target / item["path"]).read_bytes()).hexdigest())

    def test_incomplete_package_is_omitted_as_a_unit(self):
        self.approve("example:missing:1", {}).unlink()
        self.assertEqual(self.export()["missing_coordinates"], ["example:missing:1"])
        self.assertFalse((self.target / "repo/example").exists())

    def test_ambiguous_source_is_not_published(self):
        self.write(f"{cache.FABRIC}/fabric-api/1/another-hash/fabric-api-1.jar", b"untrusted")
        with self.assertRaisesRegex(ValueError, "Ambiguous"):
            self.export()
        self.assertFalse(self.target.exists())

    def test_approval_cannot_replace_gradle_verification(self):
        self.rows[0][-1] = "0" * 64
        with self.assertRaisesRegex(ValueError, "Unverified approval"):
            self.export()

    def test_prohibited_overrides_are_rejected_even_with_known_hashes(self):
        for gav in ("net.minecraft:client:1", "net.fabricmc:fabric-loom:1", "org.jcraft:jorbis:1",
                    "org.lwjgl:lwjgl-openal:1", "example:renamed:3-mojang-1"):
            self.approve(gav, {})
            with self.subTest(gav=gav), self.assertRaisesRegex(ValueError, "Prohibited dependency"):
                self.rules()
            self.rows.pop()

    def test_modified_bytes_abort_publication(self):
        self.approve("example:other:1", {}).write_bytes(b"changed")
        with self.assertRaisesRegex(ValueError, "checksum mismatch"):
            self.export()
        self.assertFalse(self.target.exists())

    def test_prohibited_content_in_approved_archive(self):
        for path in ("net/minecraft/client/Main.class", "assets/minecraft/test.png", "data/minecraft/item.json",
                     "com/mojang/Example.class", "META-INF/versions/17/net/minecraft/Example.class",
                     "META-INF/jars/minecraft-server.jar", "native/lib.so", "lib.so.1", "certs/mojangcs.cer",
                     "a.dll", "a.dylib", "../escape"):
            with self.subTest(path=path), self.assertRaisesRegex(ValueError, "Prohibited JAR entry"):
                with ZipFile(BytesIO(jar({"LICENSE-fabric-api": LICENSE, path: b"x"}))) as archive:
                    cache.inspect_jar(archive, self.rules()[API], self.rules())
        self.approve("example:other:1", {"unknown.jar": jar({})})
        with self.assertRaisesRegex(ValueError, "Unexpected nested"):
            self.export()

    def test_license_and_notice_are_required(self):
        for field, value in (("license_file", "absent"), ("notice_file", "absent")):
            rules = self.rules()
            rules[API][field] = value
            with self.subTest(field=field), self.assertRaisesRegex(ValueError, "Missing"):
                with ZipFile(BytesIO(jar({"LICENSE-fabric-api": LICENSE}))) as archive:
                    cache.inspect_jar(archive, rules[API], rules)
        self.approve("example:other:1", {"LICENSE": b"MIT"}, "LICENSE", license_id="MIT")
        with self.assertRaisesRegex(ValueError, "Invalid MIT"):
            self.export()

    def test_nested_modules_are_reviewed_and_inventoried(self):
        module = {"id": "fabric-child", "version": "1", "license": cache.APACHE}
        entries = {"fabric.mod.json": json.dumps(module), "LICENSE-fabric-child": LICENSE}
        path = "META-INF/jars/fabric-child-1.jar"
        self.rows.clear()
        self.approve(API, {"LICENSE-fabric-api": LICENSE, "fabric.mod.json": json.dumps({"jars": [{"file": path}]}),
                           path: jar(entries)}, "LICENSE-fabric-api")
        with self.assertRaisesRegex(ValueError, "Unapproved nested"):
            self.export()
        self.approve(CHILD, entries, "LICENSE-fabric-child")
        items = self.export()["artifacts"]
        nested = next(a["nested"] for a in items if "nested" in a)
        self.assertEqual([a["coordinate"] for a in nested], [CHILD])
        self.assertEqual(nested[0]["path"], path)

    def test_restore_rejects_extra_files_and_forged_manifest(self):
        self.export()
        extra = self.target / "rogue.jar"
        extra.write_bytes(b"unapproved")
        with self.assertRaisesRegex(ValueError, "Unexpected cache entry"):
            cache.verify_cache(self.target, self.rules())
        extra.unlink()
        (self.target / cache.MANIFEST).write_text("{}")
        with self.assertRaisesRegex(ValueError, "manifest mismatch"):
            cache.verify_cache(self.target, self.rules())

    def test_ci_report_only_follows_successful_verification(self):
        home = self.root / "live"
        report = self.root / cache.REPORT
        target = self.root / "fabric-seed/.gradle/caches"
        self.enterContext(patch.dict(os.environ, GRADLE_USER_HOME=str(home), RUNNER_TEMP=str(self.root)))
        self.enterContext(patch.object(cache, "load_policy", return_value=self.rules()))
        with patch.object(sys, "argv", ["ci-gradle-cache.py"]):
            cache.main()
        expected = report.read_bytes()
        self.assertEqual(expected, (target / cache.MANIFEST).read_bytes())
        with patch.object(sys, "argv", ["ci-gradle-cache.py", "--verify"]):
            report.unlink()
            cache.main()
            self.assertEqual(report.read_bytes(), expected)
            report.unlink()
            next(target.rglob("*.jar")).write_bytes(b"tampered")
            with self.assertRaisesRegex(ValueError, "checksum mismatch"):
                cache.main()
            self.assertFalse(report.exists())

    def test_metadata_alone_cannot_publish(self):
        self.rows.clear()
        gav = "org.ow2:ow2:1"
        data = b"<project><packaging>pom</packaging></project>"
        self.write("org.ow2/ow2/1/hash/ow2-1.pom", data)
        component = ET.SubElement(self.components, "component", group="org.ow2", name="ow2", version="1")
        digest = sha256(data).hexdigest()
        ET.SubElement(ET.SubElement(component, "artifact", name="ow2-1.pom"), "sha256", value=digest)
        self.rows.append([gav, cache.APACHE, "", "", "pom", digest, ""])
        with self.assertRaisesRegex(ValueError, "No complete approved packages"):
            self.export()
        self.assertFalse(self.target.exists())


if __name__ == "__main__":
    unittest.main()
