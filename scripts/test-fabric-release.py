"""Exercise frozen release JARs in non-development Fabric instances on localhost."""
import argparse
from datetime import datetime
import hashlib
import json
import os
import re
from pathlib import Path
import shutil
import socket
import subprocess
import time
from typing import NamedTuple
from urllib.request import Request, urlopen
import uuid
import zipfile

ROOT = Path(__file__).resolve().parents[1]
BASE = ROOT / ".local/f3-production"
RUNTIME = BASE / "runtime"
CACHE = ROOT / ".local/gradle-fabric-26.2/caches"
JAVA = ROOT / ".local/jdk25/bin/java.exe"
MODULES = ("forestry", "forestrybutterflies", "forestryfarms", "forestrymail")
MODULE_ARCHIVE_SUFFIXES = {
    "forestry": "",
    "forestrybutterflies": "-butterflies",
    "forestryfarms": "-farms",
    "forestrymail": "-mail",
}
PORT = 25579
PLAYERS = {"A": "FceAlpha", "B": "FceBeta", "C": "FceGamma", "D": "FceDelta",
           "E": "FceEcho", "F": "FceFoxtrot"}


class Scenario(NamedTuple):
    sizes: tuple[int, ...]
    delay_ms: int
    loss_rate: float = 0
    rejoin: bool = False
    jitter_ms: int = 0
    burst_rate: float = 0
    burst_length: int = 0
    features: bool = False
    legacy_manual: bool = False


MULTIPLAYER = {
    "stress": Scenario((6, 4), 80, jitter_ms=25, burst_rate=.04, burst_length=4),
    "concurrent": Scenario((4,), 65, loss_rate=.05),
    "jitter": Scenario((2,), 75, jitter_ms=35),
    "burst": Scenario((2,), 60, burst_rate=.04, burst_length=4),
    "pair": Scenario((2,), 50),
    "rejoin": Scenario((2,), 120, rejoin=True, legacy_manual=True),
    "features": Scenario((2,), 90, rejoin=True, jitter_ms=15, features=True),
}


def digest(path, algorithm="sha256"):
    return hashlib.new(algorithm, path.read_bytes()).hexdigest()


def release_jar(mod, properties):
    prefix = properties["modArchiveBaseName"] + MODULE_ARCHIVE_SUFFIXES[mod]
    minimum_api_release = properties["fabricApiMinVersion"].split(".")[1]
    return ROOT / "build/fabric-26.2/libs" / f"{prefix}-{properties['minecraftVersion']}-{minimum_api_release}-fabric-{properties['forestryVersion']}.jar"


def request(url):
    with urlopen(Request(url, headers={"User-Agent": "Forestry-Fabric-Release-Acceptance"}), timeout=60) as response:
        return response.read()


def fetch(path, url, expected, algorithm="sha256"):
    if not path.exists():
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(request(url))
    if digest(path, algorithm) != expected:
        raise ValueError(f"Checksum mismatch: {path}")
    return path


def artifact(group, name, version):
    candidates = list((CACHE / "modules-2/files-2.1" / group / name / version).rglob("*.jar"))
    candidates = [path for path in candidates if not path.name.endswith(("-sources.jar", "-javadoc.jar"))]
    if len(candidates) != 1:
        raise ValueError(f"Expected one verified cached artifact: {group}:{name}:{version}: {candidates}")
    return candidates[0]


def fabric_libraries(profile):
    paths = []
    for library in profile["libraries"]:
        group, name, version = library["name"].split(":")
        relative = f"{group.replace('.', '/')}/{name}/{version}/{name}-{version}.jar"
        url = library["url"] + relative
        checksum = library.get("sha256") or request(url + ".sha256").decode().split()[0]
        paths.append(str(fetch(RUNTIME / "libraries" / relative, url, checksum)))
    return paths


def prepare(runtime_only=False):
    RUNTIME.mkdir(parents=True, exist_ok=True)
    properties = dict(line.split("=", 1) for line in (ROOT / "gradle.properties").read_text().splitlines() if "=" in line and not line.startswith("#"))
    profiles = {}
    for side in ("server", "client"):
        profile = "server" if side == "server" else "profile"
        url = f"https://meta.fabricmc.net/v2/versions/loader/26.2/{properties['fabricLoaderVersion']}/{profile}/json"
        body = request(url)
        (RUNTIME / f"fabric-{side}.json").write_bytes(body)
        profiles[side] = json.loads(body)
    info = json.loads((CACHE / "fabric-loom/26.2/mojang_minecraft_info.json").read_text())
    server_jar = CACHE / "fabric-loom/26.2/minecraft-server.jar"
    if digest(server_jar, "sha1") != info["downloads"]["server"]["sha1"]:
        raise ValueError("Minecraft server bundle changed")
    server_libraries = []
    with zipfile.ZipFile(server_jar) as bundle:
        for index in ("libraries", "versions"):
            for line in bundle.read(f"META-INF/{index}.list").decode().splitlines():
                checksum, coordinate, relative = line.split("\t")
                target = (RUNTIME / index / relative).resolve()
                if not target.is_relative_to(RUNTIME.resolve()):
                    raise ValueError("Bundle path escaped runtime")
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes(bundle.read(f"META-INF/{index}/{relative}"))
                if digest(target) != checksum:
                    raise ValueError(f"Bundled library checksum mismatch: {coordinate}")
                server_libraries.append(str(target))
    client_libraries = []
    for library in info["libraries"]:
        if library.get("rules"):
            allowed = False
            for rule in library["rules"]:
                system = rule.get("os", {})
                if system.get("name", "windows") == "windows" and system.get("arch", "x86_64") in ("x86_64", "amd64"):
                    allowed = rule["action"] == "allow"
            if not allowed:
                continue
        download = library["downloads"]["artifact"]
        target = RUNTIME / "client-libraries" / download["path"]
        if not target.exists():
            group, name, version, *classifier = library["name"].split(":")
            cached = list((CACHE / "modules-2/files-2.1" / group / name / version).rglob(Path(download["path"]).name))
            if len(cached) == 1:
                target.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(cached[0], target)
        client_libraries.append(str(fetch(target, download["url"], download["sha1"], "sha1")))
    client_jar = CACHE / "fabric-loom/26.2/minecraft-client.jar"
    if digest(client_jar, "sha1") != info["downloads"]["client"]["sha1"]:
        raise ValueError("Minecraft client changed")
    copied_client = RUNTIME / "minecraft-client.jar"
    shutil.copy2(client_jar, copied_client)
    asset_index = fetch(CACHE / "fabric-loom/assets/indexes" / f"{info['assetIndex']['id']}.json",
                        info["assetIndex"]["url"], info["assetIndex"]["sha1"], "sha1")
    for entry in json.loads(asset_index.read_text())["objects"].values():
        asset = CACHE / "fabric-loom/assets/objects" / entry["hash"][:2] / entry["hash"]
        fetch(asset, f"https://resources.download.minecraft.net/{entry['hash'][:2]}/{entry['hash']}", entry["hash"], "sha1")
    runtime = {"server_classpath": fabric_libraries(profiles["server"]) + server_libraries,
               "client_classpath": fabric_libraries(profiles["client"]) + [str(copied_client)] + client_libraries,
               "asset_index": asset_index.stem}
    (RUNTIME / "manifest.json").write_text(json.dumps(runtime, indent=2) + "\n", encoding="utf-8")
    if runtime_only:
        print("Prepared checksum-verified native Fabric runtime", flush=True)
        return
    outputs = {}
    for mod in MODULES:
        source = release_jar(mod, properties)
        with zipfile.ZipFile(source) as archive:
            if any(name.startswith(("forestry/fabric/", "forestry/datagen/", "groovy/", "net/neoforged/")) for name in archive.namelist()):
                raise ValueError(f"Development contents in release: {source}")
        destination = BASE / "artifacts" / source.name
        destination.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(source, destination)
        outputs[mod] = {"path": str(destination), "sha256": digest(destination)}
    required = [artifact("net.fabricmc.fabric-api", "fabric-api", properties["fabricApiVersion"])]
    optional = [artifact("maven.modrinth", "jade", properties["jadeVersion"]), artifact("mezz.jei", "jei-26.2-fabric", properties["jeiVersion"]), artifact("net.mezzdev.config", "mezz_config-26.2-fabric", properties["mezzConfigVersion"])]
    probe = ROOT / "build/fabric-26.2/test-tools" / f"forestry-fabric-release-probe-{properties['forestryVersion']}.jar"
    manifest = {"version": properties["forestryVersion"], "loader": properties["fabricLoaderVersion"], "artifacts": outputs,
                "required": [{"path": str(path), "sha256": digest(path)} for path in required],
                "optional": [{"path": str(path), "sha256": digest(path)} for path in optional],
                "probe": {"path": str(probe), "sha256": digest(probe)}, **runtime}
    (BASE / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    print(f"Prepared frozen release {manifest['version']}", flush=True)


def instance(manifest, parent, side, mask, optional):
    game = parent / side
    mods = game / "mods"
    mods.mkdir(parents=True, exist_ok=False)
    selected = [manifest["artifacts"][MODULES[0]]] + [manifest["artifacts"][MODULES[index + 1]] for index in range(3) if mask & (1 << index)]
    selected += manifest["required"] + (manifest["optional"] if optional else [])
    if side == "client":
        selected.append(manifest["probe"])
        (game / "options.txt").write_text("onboardAccessibility:false\ntutorialStep:none\nrenderDistance:3\nsimulationDistance:5\nmaxFps:60\nguiScale:2\nsoundCategory_master:0.0\n", encoding="utf-8")
    for entry in selected:
        source = Path(entry["path"])
        if digest(source) != entry["sha256"]:
            raise ValueError(f"Frozen artifact changed: {source}")
        shutil.copy2(source, mods / source.name)
    return game


def offline_uuid(player):
    return uuid.UUID(bytes=hashlib.md5(f"OfflinePlayer:{player}".encode()).digest(), version=3)


def launch(manifest, side, game, mask, *, player="ForestryF3", port=None, extra_jvm=(), size=(1280, 720)):
    arguments = [str(JAVA), "-Xmx2G", "-Dfabric.development=false", "--enable-native-access=ALL-UNNAMED", "--sun-misc-unsafe-memory-access=allow",
                 *extra_jvm, "-cp", os.pathsep.join(manifest[f"{side}_classpath"])]
    if side == "client":
        for folder in ("java", "jna", "lwjgl", "netty"):
            (game / "natives" / folder).mkdir(parents=True, exist_ok=True)
        arguments += [f"-Dforestry.releaseProbe.directory={game}", f"-Dforestry.releaseProbe.modules={mask}",
                      f"-Djava.library.path={game / 'natives/java'}", f"-Dio.netty.native.workdir={game / 'natives/netty'}",
                      f"-Dorg.lwjgl.system.SharedLibraryExtractPath={game / 'natives/lwjgl'}", f"-Djna.tmpdir={game / 'natives/jna'}",
                      "net.fabricmc.loader.impl.launch.knot.KnotClient", "--version", manifest["version"], "--gameDir", str(game),
                      "--assetsDir", str(CACHE / "fabric-loom/assets"), "--assetIndex", manifest["asset_index"], "--username", player,
                      "--uuid", str(offline_uuid(player)), "--accessToken", "0",
                      "--userType", "legacy", "--quickPlayMultiplayer", f"127.0.0.1:{port or PORT}",
                      "--width", str(size[0]), "--height", str(size[1])]
        if extra_jvm:
            arguments += ["--graphicsBackend", "OPENGL"]
    else:
        arguments += ["net.fabricmc.loader.impl.launch.knot.KnotServer", "--nogui"]
    log = game / "console.log"
    with log.open("w", encoding="utf-8") as output:
        process = subprocess.Popen(arguments, cwd=game, stdin=subprocess.PIPE, stdout=output, stderr=subprocess.STDOUT, text=True,
                                   creationflags=subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0)
    (game / "launch.json").write_text(json.dumps(arguments, indent=2), encoding="utf-8")
    return process, log


def wait(process, predicate, description, timeout=240):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if predicate():
            return
        if process.poll() is not None:
            raise RuntimeError(f"Process exited ({process.returncode}) before {description}")
        time.sleep(0.5)
    raise TimeoutError(description)


def command(process, text):
    process.stdin.write(text + "\n")
    process.stdin.flush()


def stop(process):
    if process.poll() is None:
        try:
            command(process, "stop")
            process.wait(timeout=40)
        except (OSError, subprocess.TimeoutExpired):
            process.kill()
            process.wait()


def run(eula_from, clients, modules, append=False):
    if not eula_from or "eula=true" not in Path(eula_from).read_text().splitlines():
        raise ValueError("Provide an existing user-accepted Minecraft EULA file using --eula-from; this tool never accepts it")
    manifest = json.loads((BASE / "manifest.json").read_text())
    root = BASE / "runs" / f"{manifest['artifacts']['forestry']['sha256'][:12]}-{time.time_ns()}"
    cases = [(mask, False, False) for mask in modules]
    if clients:
        cases += [(0, False, True), (7, False, True), (7, True, False), (7, True, True)]
    results = json.loads((BASE / "results.json").read_text()) if append and (BASE / "results.json").exists() else []
    (BASE / "results.json").write_text(json.dumps(results, indent=2) + "\n", encoding="utf-8")
    for index, (mask, server_optional, client_optional) in enumerate(cases):
        case = root / f"{index}-modules-{mask}-server-{server_optional}-client-{client_optional}"
        server_game = instance(manifest, case, "server", mask, server_optional)
        shutil.copy2(eula_from, server_game / "eula.txt")
        terrain = "level-type=minecraft:normal\ngenerate-structures=true\nlevel-seed=2622026\n" if mask == 7 else (
            "level-type=minecraft:flat\ngenerate-structures=false\n"
            'generator-settings={"biome":"minecraft:plains","layers":[{"block":"minecraft:bedrock","height":1},{"block":"minecraft:dirt","height":2},{"block":"minecraft:grass_block","height":1}],"structure_overrides":[]}\n')
        (server_game / "server.properties").write_text(
            f"server-ip=127.0.0.1\nserver-port={PORT}\nonline-mode=false\nenforce-secure-profile=false\n"
            "level-name=acceptance\n" + terrain +
            "view-distance=3\nsimulation-distance=3\nmax-players=2\npause-when-empty-seconds=0\n", encoding="utf-8")
        for phase in ("initial", "restart"):
            server, log = launch(manifest, "server", server_game, mask)
            client = None
            try:
                wait(server, lambda: "Done (" in log.read_text(errors="replace"), "server ready")
                if clients and mask in (0, 7) and phase == "initial":
                    client_game = instance(manifest, case, "client", mask, client_optional)
                    client, client_log = launch(manifest, "client", client_game, mask)
                    wait(client, lambda: (client_game / "client.ready").exists(), "client join")
                    command(server, "op ForestryF3\ngamemode creative ForestryF3\nfill -6 99 -6 6 99 6 minecraft:stone\nfill -6 100 -6 6 106 6 minecraft:air\nsetblock 0 100 3 forestry:carpenter\ntp ForestryF3 0.5 100 0.5 0 10\nitem replace entity ForestryF3 weapon.mainhand with forestry:portable_analyzer")
                    (client_game / "begin").write_text("server fixtures ready\n")
                    wait(client, lambda: (client_game / "client.reload").exists(), "real menus and genome command")
                    command(server, "reload")
                    if client.wait(timeout=180) != 0 or not (client_game / "client.passed").exists():
                        raise RuntimeError(f"Native release client failed: {client_log}")
                    check_log(client_log)
                else:
                    before = log.read_text(errors="replace").count("Loaded 50 tree species")
                    command(server, "reload")
                    wait(server, lambda: log.read_text(errors="replace").count("Loaded 50 tree species") > before, "server reload")
                command(server, "save-all flush\nstop")
                if server.wait(timeout=90) != 0:
                    raise RuntimeError(f"Dedicated server failed: {log}")
                text = log.read_text(errors="replace")
                check_log(log)
                if "All dimensions are saved" not in text or not (server_game / "acceptance/level.dat").exists():
                    raise RuntimeError("Server save was not confirmed")
                if "forestry_f2_tests" in text or "forestry_datagen" in text or "forestry_release_probe" in text:
                    raise RuntimeError("Acceptance driver or development mod leaked into the production server")
                saved_log = server_game / f"console-{phase}.log"
                shutil.copy2(log, saved_log)
                results = [item for item in results if (item["mask"], item["server_optional"], item["client_optional"], item["phase"])
                           != (mask, server_optional, client_optional, phase)]
                results.append({"mask": mask, "server_optional": server_optional, "client_optional": client_optional,
                                "client": clients and mask in (0, 7) and phase == "initial", "phase": phase, "status": "passed", "directory": str(case), "log_sha256": digest(saved_log)})
                (BASE / "results.json").write_text(json.dumps(results, indent=2) + "\n", encoding="utf-8")
                print(json.dumps(results[-1]), flush=True)
            finally:
                if client is not None and client.poll() is None:
                    client.kill()
                    client.wait()
                stop(server)


def check_log(path):
    pattern = r"Couldn't parse|Error loading recipe|Failed to load registries|Failed to parse.*forestry|Unknown registry key.*forestry|Missing (?:item model|textures in model).*forestry|Failed to load blockstate.*forestry|Missing model for variant:.*forestry|Error loading item model.*forestry|Unable to bake.*forestry|Missing referenced model.*forestry|Mixin apply.*failed|FORESTRY_F3_RELEASE_CLIENT_FAILED"
    errors = re.findall(pattern, path.read_text(errors="replace"), re.IGNORECASE)
    if errors:
        raise RuntimeError(f"Release resource or runtime errors in {path}: {errors}")


def multiplayer_inputs(args):
    if not args.eula_from or not args.eula_from.is_file() or "eula=true" not in args.eula_from.read_text().splitlines():
        raise ValueError("Use --eula-from with an existing user-accepted EULA file")
    if not args.runtime_manifest.is_file():
        raise FileNotFoundError("Prepare the Fabric runtime first with test-fabric-release.py runtime")
    runtime = json.loads(args.runtime_manifest.read_text(encoding="utf-8"))
    properties = dict(line.split("=", 1) for line in (ROOT / "gradle.properties").read_text().splitlines()
                      if "=" in line and not line.startswith("#"))
    version = properties["minecraftVersion"]
    runtime["version"] = version
    if not (CACHE / "fabric-loom/assets/indexes" / f"{runtime['asset_index']}.json").is_file():
        raise ValueError(f"Missing local assets for {args.runtime_manifest}")
    for side in ("server", "client"):
        libs = [Path(p) for p in runtime[f"{side}_classpath"]]
        if not all(p.is_file() for p in libs) or f"fabric-loader-{properties['fabricLoaderVersion']}.jar" not in {p.name for p in libs}:
            raise ValueError(f"Missing or outdated {side} runtime in {args.runtime_manifest}")
        game = f"server-{version}.jar" if side == "server" else "minecraft-client.jar"
        cached = "minecraft-extracted_server.jar" if side == "server" else "minecraft-client.jar"
        if not any(p.name == game and digest(p) == digest(CACHE / "fabric-loom" / version / cached) for p in libs):
            raise ValueError(f"Expected Minecraft {version} {side} runtime")
    build = ROOT / "build/fabric-26.2"
    isolation = json.loads((build / "reports/f3/isolation.json").read_text())
    if isolation["status"] != "passed" or {m["modId"] for m in isolation["modules"].values()} != set(MODULES):
        raise ValueError("Run checkFabricF3 before multiplayer validation")
    jars = {}
    for entry in isolation["modules"].values():
        jar = args.jars_dir / entry["jar"]
        if digest(jar) != entry["sha256"]:
            raise ValueError(f"Changed release artifact: {jar}")
        jars[jar] = entry["sha256"]
    probe = args.multiplayer_probe or build / "test-tools" / f"forestry-fabric-multiplayer-probe-{properties['forestryVersion']}.jar"
    api = artifact("net.fabricmc.fabric-api", "fabric-api", properties["fabricApiVersion"])
    jei = artifact("mezz.jei", f"jei-{version}-fabric", properties["jeiVersion"])
    config = artifact("net.mezzdev.config", f"mezz_config-{version}-fabric", properties["mezzConfigVersion"])
    jars.update({p: digest(p) for p in (api, probe)})
    return runtime, jars, {p: digest(p) for p in (jei, config)}, probe.resolve()


def wait_for_players(root, server, clients):
    deadline = time.monotonic() + 420
    while time.monotonic() < deadline:
        if (root / "failed").exists():
            raise RuntimeError((root / "failed").read_text(encoding="utf-8"))
        if server.poll() is not None:
            raise RuntimeError(f"Server exited early with code {server.returncode}")
        for role, client in clients.items():
            if client.poll() is not None and (client.returncode or not (root / f"{role}-pass").exists()):
                raise RuntimeError(f"Client {role} exited without passing, see {root / role / 'console.log'}")
        if (root / "S-pass").exists() and all(c.returncode == 0 for c in clients.values()):
            return
        time.sleep(0.25)
    raise TimeoutError(f"Multiplayer probes timed out in {root}")


def multiplayer_case(args, scenario, count, rounds, root, runtime, jars, optional, probe):
    from fabric_multiplayer_network import MultiplayerNetwork

    delay, reconnect = scenario.delay_ms, scenario.rejoin
    players = list(PLAYERS)[:count]
    with socket.socket() as reserve:
        reserve.bind(("127.0.0.1", 0))
        port = reserve.getsockname()[1]
    for role in ["server", *players]:
        mods = root / role / "mods"
        mods.mkdir(parents=True)
        for source, expected in (jars | optional if role == "A" else jars).items():
            target = mods / source.name
            shutil.copy2(source, target)
            if digest(target) != expected:
                raise ValueError(f"Unverified test input: {target}")
        if role != "server":
            # The default graphics preset overrides the short render distance on first launch.
            (mods.parent / "options.txt").write_text(
                'version:4903\nlang:zh_cn\nguiScale:2\ngraphicsPreset:"custom"\nmipmapLevels:0\nrenderClouds:"false"\n'
                "renderDistance:3\nsimulationDistance:5\npauseOnLostFocus:false\n"
                "onboardAccessibility:false\ntutorialStep:none\nskipMultiplayerWarning:true\n"
                f"maxFps:{30 if count >= 4 else 60}\n"
                "soundCategory_master:0.0\nenableVsync:false\nfullscreen:false\n", encoding="utf-8")
    game = root / "server"
    shutil.copy2(args.eula_from, game / "eula.txt")
    advancements = game / "mp-world/players/advancements"
    if scenario.legacy_manual:
        # Before the fix, B earned the root advancement but its loot table was absent.
        # Leave inventory and mod data empty. A enters the same world as a new player.
        advancements.mkdir(parents=True)
        earned = datetime.fromisoformat("2026-12-31T12:00:00+00:00")
        date_format = "%Y-%m-%d %H:%M:%S %z"
        legacy = {"forestry:root": {"criteria": {"used_forestry": earned.strftime(date_format)}, "done": True},
                  "DataVersion": 4903}
        (advancements / f"{offline_uuid(PLAYERS['B'])}.json").write_text(json.dumps(legacy), encoding="utf-8")
    if scenario.features:
        config = game / "mp-world/serverconfig/forestry-server.json"
        config.parent.mkdir(parents=True)
        config.write_text(json.dumps({"bog_earth_maturation_chance": 1}) + "\n", encoding="utf-8")
    (game / "server.properties").write_text(
        f"server-ip=127.0.0.1\nserver-port={port}\nmax-players={count}\nonline-mode=false\nenforce-secure-profile=false\n"
        "level-name=mp-world\nlevel-type=minecraft:flat\ngenerate-structures=false\ngamemode=survival\n"
        'generator-settings={"biome":"minecraft:plains","layers":[{"block":"minecraft:bedrock","height":1},'
        '{"block":"minecraft:dirt","height":2},{"block":"minecraft:grass_block","height":1}],"structure_overrides":[]}\n'
        "difficulty=peaceful\nspawn-protection=0\nview-distance=3\nsimulation-distance=3\npause-when-empty-seconds=0\n",
        encoding="utf-8")
    jvm = [f"-XX:ActiveProcessorCount={2 if count > 4 else 4}", f"-Dmp.dir={root}",
           f"-Dmp.players={count}", f"-Dmp.delay={delay}", f"-Dmp.rounds={rounds}",
           f"-Dmp.rejoin={str(reconnect).lower()}", f"-Dmp.features={str(scenario.features).lower()}"]
    network = MultiplayerNetwork(port, players, delay, scenario.loss_rate, args.loss_seed,
                                 jitter_ms=scenario.jitter_ms, burst_rate=scenario.burst_rate,
                                 burst_length=scenario.burst_length)
    clients = {}
    server, log = launch(runtime, "server", game, 7, extra_jvm=[*jvm, "-Dmp.role=S"])
    try:
        wait(server, lambda: "Done (" in log.read_text(errors="replace"), "dedicated server ready")
        with network:
            for role in players:
                endpoint = network.ports[role]
                clients[role], _ = launch(runtime, "client", root / role, 7, player=PLAYERS[role], port=endpoint,
                                          extra_jvm=[*jvm, f"-Dmp.role={role}", f"-Dmp.port={endpoint}"], size=(854, 480))
            wait_for_players(root, server, clients)
        command(server, "save-all flush")
    finally:
        for client in clients.values():
            if client.poll() is None:
                client.kill()
                client.wait()
        stop(server)
        (root / "network.json").write_text(json.dumps(network.stats(), indent=2) + "\n")
    shutdown = log.read_text(errors="replace").rpartition("Stopping server")[2]
    if server.returncode or "All dimensions are saved" not in shutdown:
        raise RuntimeError(f"Unclean server shutdown in {root}")
    network.verify()
    if reconnect and network.stats()["players"]["B"]["connections"] < 2:
        raise AssertionError("Missing the second TCP connection for player B")
    for role in ["server", *players]:
        check_log(root / role / "console.log")
    report = root / "verification.log"
    with report.open("w", encoding="utf-8") as out:
        if reconnect:
            for role in players:
                path = advancements / f"{offline_uuid(PLAYERS[role])}.json"
                progress = json.loads(path.read_text(encoding="utf-8"))["forestry:root"]
                if not progress["done"]:
                    raise AssertionError(f"Missing root advancement for {role}")
                legacy_player = scenario.legacy_manual and role == "B"
                if legacy_player and datetime.strptime(progress["criteria"]["used_forestry"], date_format) != earned:
                    raise AssertionError("Legacy root advancement was replaced instead of preserved")
                print(f"Manual {role}: {'legacy' if legacy_player else 'new'} root={progress['criteria']['used_forestry']}",
                      file=out, flush=True)
        verification = subprocess.run(
            [str(JAVA), "-cp", os.pathsep.join([str(probe), *runtime["client_classpath"]]),
             "forestry.fabric.multiplayer.MultiplayerVerification", str(root), str(count), str(reconnect).lower(), str(rounds),
             str(scenario.features).lower()],
            cwd=root, stdout=out, stderr=subprocess.STDOUT, timeout=60)
    if verification.returncode or "FORESTRY_MULTIPLAYER_VERIFIED" not in report.read_text(errors="replace"):
        raise RuntimeError(f"Saved inventory or screenshot verification failed, see {report}")


def multiplayer(args):
    from fabric_multiplayer_capacity import assess, measure

    inputs = None
    root = ROOT / ".local/f3-multiplayer" / str(time.time_ns())
    root.mkdir(parents=True)
    results = {}
    summary = root / "results.json"
    print(f"Multiplayer report: {summary}", flush=True)
    for name in (MULTIPLAYER if args.scenario == "all" else [args.scenario]):
        scenario = MULTIPLAYER[name]
        host = measure(root)
        checks = [assess(host, size, args.player_limit) for size in scenario.sizes]
        count = next((check["players"] for check in checks if not check["reasons"]), 0)
        rounds = args.stress_rounds if name == "stress" else 1
        case = root / name
        result = results[name] = dict(status="pending", host=host, checks=checks, players=count, rounds=rounds)
        print(f"FORESTRY_MULTIPLAYER_PREFLIGHT {name} {json.dumps(result)}", flush=True)
        if count and count != scenario.sizes[0]:
            print(f"FORESTRY_MULTIPLAYER_DOWNSIZED {name} {scenario.sizes[0]} -> {count}: "
                  f"{', '.join(checks[0]['reasons'])}", flush=True)
        try:
            if not count:
                result["status"] = "skipped"
                print(f"FORESTRY_MULTIPLAYER_SKIPPED {name} {', '.join(checks[-1]['reasons'])}", flush=True)
                continue
            if args.preflight_only:
                result["status"] = "eligible"
                continue
            # A small or headless runner needs no game assets or EULA for skipped cases.
            if inputs is None:
                inputs = multiplayer_inputs(args)
            result.update(directory=str(case), status="running")
            summary.write_text(json.dumps(results, indent=2) + "\n")
            print(f"Starting multiplayer {name} with {count} players in {case}", flush=True)
            multiplayer_case(args, scenario, count, rounds, case, *inputs)
            result["status"] = "passed"
            print(f"FORESTRY_MULTIPLAYER_PASSED {name}", flush=True)
        except Exception as error:
            result.update(status="failed", error=str(error))
            raise
        finally:
            summary.write_text(json.dumps(results, indent=2) + "\n")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=("prepare", "runtime", "run", "multiplayer"))
    parser.add_argument("--runtime-manifest", type=Path, default=RUNTIME / "manifest.json")
    parser.add_argument("--multiplayer-probe", type=Path)
    parser.add_argument("--jars-dir", type=Path, default=ROOT / "build/fabric-26.2/libs")
    parser.add_argument("--scenario", choices=["all", *MULTIPLAYER], default="all")
    parser.add_argument("--loss-seed", type=int, default=262)
    parser.add_argument("--player-limit", type=int, choices=(0, 2, 4, 6), default=6,
                        help="Upper bound on concurrent game clients, subject to resource checks")
    parser.add_argument("--stress-rounds", type=int, choices=range(2, 17), default=5)
    parser.add_argument("--preflight-only", action="store_true", help="Assess multiplayer capacity without starting games")
    parser.add_argument("--eula-from", type=Path)
    parser.add_argument("--clients", action="store_true")
    parser.add_argument("--append", action="store_true")
    parser.add_argument("--modules", type=int, nargs="+", default=list(range(8)))
    args = parser.parse_args()
    if any(mask < 0 or mask > 7 for mask in args.modules):
        parser.error("Modules must be masks 0..7")
    if args.action in ("prepare", "runtime"):
        prepare(args.action == "runtime")
    elif args.action == "multiplayer":
        multiplayer(args)
    else:
        run(args.eula_from, args.clients, args.modules, args.append)
