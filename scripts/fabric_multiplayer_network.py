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
                delivered=0, bytes=0, mean_delay_ms=0.0)


class MultiplayerNetwork:
    """Run a separate ordered, full-duplex virtual link for each player."""

    def __init__(self, server_port, players, delay_ms, loss_rate, seed):
        if not 0 <= loss_rate < 1 or not 0 <= delay_ms < 60_000:
            raise ValueError("Expected loss in [0, 1) and one-way delay in [0, 60000) ms")
        if not players or len(set(players)) != len(players):
            raise ValueError("Provide distinct player identifiers")
        self.server_port = server_port
        self.delay_ms = delay_ms
        self.loss_rate = loss_rate
        self.seed = seed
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
                    rng = random.Random(f"{session}:{direction}")
                    tasks.create_task(self._pipe(reader, writer, counters[direction], rng))
        except* (ConnectionResetError, ConnectionAbortedError, BrokenPipeError):
            # A player can disconnect with packets still in flight, including during the rejoin test.
            pass
        except* Exception as errors:
            self.errors.append(f"{role}: {errors!r}")
        finally:
            client_out.close()
            if server_out:
                server_out.close()

    async def _pipe(self, reader, writer, counters, rng):
        # Keep a bounded window in flight. A missing virtual packet stalls delivery, not transmission.
        window = asyncio.Queue(maxsize=256)

        async def transmit(packet, packet_seed):
            start = self._loop.time()
            # Each packet has its own retry stream, independent of task scheduling.
            draws = random.Random(packet_seed)
            delay = self.delay_ms / 1000
            for retry in range(33):
                counters["attempts"] += 1
                if retry:
                    counters["retransmitted"] += 1
                if draws.random() >= self.loss_rate:
                    await asyncio.sleep(delay)
                    return packet, retry, start
                # Lost attempts never enter the receiving stream. Retry from the retained copy after one RTT.
                counters["dropped"] += 1
                await asyncio.sleep(max(2 * delay, .001))
            raise RuntimeError("Virtual link exceeded 32 retries on one packet")

        async def receive():
            while data := await reader.read(PACKET_BYTES):
                counters["packets"] += 1
                await window.put(tasks.create_task(transmit(data, rng.getrandbits(64))))
            await window.put(None)

        async with asyncio.TaskGroup() as tasks:
            tasks.create_task(receive())
            while pending := await window.get():
                data, losses, start = await pending
                writer.write(data)
                await writer.drain()
                counters["bytes"] += len(data)
                counters["delivered"] += 1
                elapsed = (self._loop.time() - start) * 1000
                counters["mean_delay_ms"] += (elapsed - counters["mean_delay_ms"]) / counters["delivered"]
                if losses:
                    counters["recovered"] += 1
            writer.write_eof()

    def stats(self):
        return dict(delay_ms=self.delay_ms, loss_rate=self.loss_rate, seed=self.seed,
                    players=deepcopy(self.players), errors=list(self.errors))

    def verify(self):
        if self.errors:
            raise RuntimeError(f"Multiplayer link failures: {self.errors}")
        for role, player in self.players.items():
            for direction in ("upstream", "downstream"):
                stats = player[direction]
                if not stats["bytes"]:
                    raise AssertionError(f"No {direction} traffic for {role}")
                if self.loss_rate and not stats["recovered"]:
                    raise AssertionError(f"No {direction} packet recovered after loss for {role}: {stats}")
