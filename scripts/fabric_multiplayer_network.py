"""Loopback-only link for the dedicated Fabric multiplayer regression (Python 3.11+)."""
import asyncio
from concurrent.futures import Future
from copy import deepcopy
import random
import threading


LOOPBACK = "127.0.0.1"
PACKET_BYTES = 1200


def _counters():
    return dict(packets=0, attempts=0, dropped=0, retransmitted=0, recovered=0,
                delivered=0, bytes=0, mean_delay_ms=0.0, min_jitter_ms=None, max_jitter_ms=None,
                bursts=0, burst_dropped=0, burst_recovered=0, bursts_recovered=0, random_recovered=0)


class MultiplayerNetwork:
    """Run a separate ordered, full-duplex virtual link for each player."""

    def __init__(self, server_port, players, delay_ms, loss_rate, seed, *,
                 jitter_ms=0, burst_rate=0, burst_length=0):
        if not 0 <= loss_rate < 1 or not 0 <= delay_ms < 60_000:
            raise ValueError("Expected loss in [0, 1) and one-way delay in [0, 60000) ms")
        if not 0 <= jitter_ms <= delay_ms:
            raise ValueError("Jitter must be between zero and the one-way delay")
        if type(burst_length) is not int or not (
                (burst_rate == 0 and burst_length == 0) or (0 < burst_rate <= 1 and burst_length >= 2)):
            raise ValueError("Use a burst probability in (0, 1] and at least two packets, or zero for both")
        if not players or len(set(players)) != len(players):
            raise ValueError("Provide distinct player identifiers")
        self.server_port = server_port
        self.delay_ms = delay_ms
        self.loss_rate = loss_rate
        self.seed = seed
        self.jitter_ms = jitter_ms
        self.burst_rate = burst_rate
        self.burst_length = burst_length
        self.players = {p: dict(connections=0, upstream=_counters(), downstream=_counters()) for p in players}
        self.ports = {}
        self.errors = []
        self._ready = Future()
        self._thread = threading.Thread(target=self._run, name="fabric-multiplayer-network")

    def __enter__(self):
        self._thread.start()
        self._ready.result()
        return self

    def __exit__(self, *_):
        if self._thread.is_alive():
            self._loop.call_soon_threadsafe(self._stop.set)
        self._thread.join()

    def _run(self):
        try:
            asyncio.run(self._serve())
        except Exception as exc:
            if self._ready.done():
                self.errors.append(repr(exc))
            else:
                self._ready.set_exception(exc)

    async def _serve(self):
        self._loop = asyncio.get_running_loop()
        self._stop = asyncio.Event()
        listeners = []
        try:
            for role in self.players:
                listener = await asyncio.start_server(
                    lambda r, w, player=role: self._connect(player, r, w), LOOPBACK, 0)
                listeners.append(listener)
                self.ports[role] = listener.sockets[0].getsockname()[1]
            self._ready.set_result(None)
            await self._stop.wait()
        finally:
            for listener in listeners:
                listener.close()

    async def _connect(self, role, client_in, client_out):
        counters = self.players[role]
        counters["connections"] += 1
        session = f"{self.seed}:{role}:{counters['connections']}"
        server_out = None
        try:
            server_in, server_out = await asyncio.open_connection(LOOPBACK, self.server_port)
            async with asyncio.TaskGroup() as tasks:
                for direction, reader, writer in (("upstream", client_in, server_out),
                                                   ("downstream", server_in, client_out)):
                    effects = self._packet_effects(f"{session}:{direction}")
                    tasks.create_task(self._pipe(reader, writer, counters[direction], effects))
        except* (ConnectionResetError, ConnectionAbortedError, BrokenPipeError):
            # A player can disconnect with packets still in flight, including during the rejoin test.
            pass
        except* Exception as errors:
            self.errors.append(f"{role}: {errors!r}")
        finally:
            client_out.close()
            if server_out:
                server_out.close()

    def _packet_effects(self, stream):
        # Make decisions in wire order. Task scheduling and jitter must not change the loss sequence.
        seeds = random.Random(stream)
        offsets = random.Random(f"{stream}:jitter")
        bursts = random.Random(f"{stream}:burst")
        index = 0
        while True:
            if index:
                index = index + 1 if index < self.burst_length else 0
            if not index and bursts.random() < self.burst_rate:
                index = 1
            yield seeds.getrandbits(64), offsets.uniform(-self.jitter_ms, self.jitter_ms), index

    async def _pipe(self, reader, writer, counters, effects):
        # Keep a bounded window in flight. A missing virtual packet stalls delivery, not transmission.
        window = asyncio.Queue(maxsize=256)

        async def transmit(packet, packet_seed, jitter, burst_index):
            start = self._loop.time()
            # Each packet has its own retry stream, independent of task scheduling.
            draws = random.Random(packet_seed)
            delay = (self.delay_ms + jitter) / 1000
            for retry in range(33):
                counters["attempts"] += 1
                if retry:
                    counters["retransmitted"] += 1
                if not retry and burst_index:
                    counters["bursts"] += burst_index == 1
                    counters["burst_dropped"] += 1
                elif draws.random() >= self.loss_rate:
                    await asyncio.sleep(delay)
                    return packet, retry, start, jitter, burst_index
                # Lost attempts never enter the receiving stream. Retry from the retained copy after one RTT.
                counters["dropped"] += 1
                await asyncio.sleep(max(2 * self.delay_ms / 1000, .001))
            raise RuntimeError("Virtual link exceeded 32 retries on one packet")

        async def receive():
            while data := await reader.read(PACKET_BYTES):
                counters["packets"] += 1
                await window.put(tasks.create_task(transmit(data, *next(effects))))
            await window.put(None)

        async with asyncio.TaskGroup() as tasks:
            tasks.create_task(receive())
            while pending := await window.get():
                data, losses, start, jitter, burst_index = await pending
                writer.write(data)
                await writer.drain()
                counters["bytes"] += len(data)
                counters["delivered"] += 1
                elapsed = (self._loop.time() - start) * 1000
                counters["mean_delay_ms"] += (elapsed - counters["mean_delay_ms"]) / counters["delivered"]
                if counters["min_jitter_ms"] is None or jitter < counters["min_jitter_ms"]:
                    counters["min_jitter_ms"] = jitter
                if counters["max_jitter_ms"] is None or jitter > counters["max_jitter_ms"]:
                    counters["max_jitter_ms"] = jitter
                if losses:
                    counters["recovered"] += 1
                    if not burst_index or losses > 1:
                        counters["random_recovered"] += 1
                if burst_index:
                    # Delivery of the last packet proves that all earlier packets in this burst arrived.
                    counters["burst_recovered"] += 1
                    counters["bursts_recovered"] += burst_index == self.burst_length
            writer.write_eof()

    def stats(self):
        return dict(delay_ms=self.delay_ms, loss_rate=self.loss_rate, seed=self.seed,
                    jitter_ms=self.jitter_ms, burst_rate=self.burst_rate, burst_length=self.burst_length,
                    players=deepcopy(self.players), errors=list(self.errors))

    def verify(self):
        if self.errors:
            raise RuntimeError(f"Multiplayer link failures: {self.errors}")
        for role, player in self.players.items():
            for direction in ("upstream", "downstream"):
                stats = player[direction]
                if not stats["bytes"]:
                    raise AssertionError(f"No {direction} traffic for {role}")
                if self.loss_rate and not stats["random_recovered"]:
                    raise AssertionError(f"No {direction} packet recovered after loss for {role}: {stats}")
                if self.jitter_ms and not stats["min_jitter_ms"] < stats["max_jitter_ms"]:
                    raise AssertionError(f"No {direction} delay variation for {role}: {stats}")
                if self.burst_rate and not stats["bursts_recovered"]:
                    raise AssertionError(f"No complete {direction} burst recovered for {role}: {stats}")
