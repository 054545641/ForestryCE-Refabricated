"""Admission checks for the Windows release server and graphical clients."""
import ctypes
import os
import shutil
import time


class MemoryStatus(ctypes.Structure):
    _fields_ = [("length", ctypes.c_uint32), ("load", ctypes.c_uint32)] + [
        (name, ctypes.c_uint64) for name in ("total", "available", "commit_limit", "commit_available",
                                             "virtual", "virtual_available", "extended")
    ]


def _windows_capacity():
    kernel = ctypes.WinDLL("kernel32", use_last_error=True)
    user = ctypes.WinDLL("user32", use_last_error=True)

    def checked(ok):
        if not ok:
            raise ctypes.WinError(ctypes.get_last_error())

    def times():
        idle, system, application = (ctypes.c_uint64() for _ in range(3))
        checked(kernel.GetSystemTimes(ctypes.byref(idle), ctypes.byref(system), ctypes.byref(application)))
        # Windows includes idle time in the kernel counter.
        return idle.value, system.value + application.value

    process, system = ctypes.c_size_t(), ctypes.c_size_t()
    kernel.GetCurrentProcess.restype = ctypes.c_void_p
    checked(kernel.GetProcessAffinityMask(ctypes.c_void_p(kernel.GetCurrentProcess()),
                                          ctypes.byref(process), ctypes.byref(system)))
    user.GetProcessWindowStation.restype = ctypes.c_void_p
    flags = (ctypes.c_uint32 * 3)()
    # UOI_FLAGS and WSF_VISIBLE distinguish an interactive session from a service.
    checked(user.GetUserObjectInformationW(ctypes.c_void_p(user.GetProcessWindowStation()), 1,
                                           ctypes.byref(flags), ctypes.sizeof(flags), None))
    desktop = bool(flags[2] & 1) and user.GetSystemMetrics(80) > 0
    idle, total = times()
    time.sleep(1)
    idle_end, total_end = times()
    if total_end <= total or not 0 <= idle_end - idle <= total_end - total:
        raise OSError("Invalid CPU time sample")
    memory = MemoryStatus(length=ctypes.sizeof(MemoryStatus))
    checked(kernel.GlobalMemoryStatusEx(ctypes.byref(memory)))
    return dict(cpus=process.value.bit_count(), idle_fraction=(idle_end - idle) / (total_end - total),
                memory_bytes=min(memory.available, memory.commit_available), desktop=desktop)


def measure(directory):
    if os.name != "nt":
        return {"unavailable": "The graphical release launcher requires Windows and an interactive desktop"}
    try:
        return {**_windows_capacity(), "disk_bytes": shutil.disk_usage(directory).free}
    except (OSError, AttributeError) as exc:
        return {"unavailable": f"Unable to measure the host: {exc}"}


def assess(host, players, limit):
    # Allow two logical CPUs per graphical client for concurrent atlas loading.
    # Reserve native memory on top of the 2 GiB JVM heaps and leave headroom for the host.
    required = dict(cpus=2 * players, idle_cpus=players,
                    memory_bytes=int((2.5 * (players + 1) + 2) * 2**30),
                    disk_bytes=(2**31 + players * 2**28))
    reasons = []
    if players > limit:
        reasons.append(f"player limit {limit}")
    if "unavailable" in host:
        reasons.append(host["unavailable"])
    else:
        if not host["desktop"]:
            reasons.append("no interactive desktop")
        if host["cpus"] < required["cpus"]:
            reasons.append("too few logical CPUs")
        if host["cpus"] * host["idle_fraction"] < required["idle_cpus"]:
            reasons.append("insufficient idle CPU capacity")
        if host["memory_bytes"] < required["memory_bytes"]:
            reasons.append("insufficient available RAM or commit space")
        if host["disk_bytes"] < required["disk_bytes"]:
            reasons.append("insufficient free disk space")
    return {"players": players, "required": required, "reasons": reasons}
