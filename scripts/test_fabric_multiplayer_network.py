"""Exercise the Fabric multiplayer link with a local TCP echo endpoint."""
from concurrent.futures import ThreadPoolExecutor
from itertools import islice
import os
import socket
import socketserver
import struct
import threading
import time
import unittest

from fabric_multiplayer_network import LOOPBACK, MultiplayerNetwork


class Echo(socketserver.BaseRequestHandler):
    def handle(self):
        while data := self.request.recv(16384):
            self.request.sendall(data)


def exchange(port, payload):
    with socket.create_connection((LOOPBACK, port), timeout=10) as client:
        client.sendall(payload)
        client.shutdown(socket.SHUT_WR)
        with client.makefile("rb") as stream:
            return stream.read()


class MultiplayerNetworkTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        endpoint = socketserver.ThreadingTCPServer((LOOPBACK, 0), Echo)
        cls.port = endpoint.server_address[1]
        threading.Thread(target=endpoint.serve_forever, daemon=True).start()
        cls.addClassCleanup(endpoint.server_close)
        cls.addClassCleanup(endpoint.shutdown)

    def test_four_concurrent_links_preserve_every_byte(self):
        players = list("ABCD")
        with MultiplayerNetwork(self.port, players, 2, .15, 262) as network:
            with ThreadPoolExecutor(max_workers=len(players)) as executor:
                transfers = {}
                for role in players:
                    payload = (role.encode() + bytes(range(256))) * 2048
                    transfers[role] = executor.submit(exchange, network.ports[role], payload), payload
                for role, (transfer, payload) in transfers.items():
                    self.assertEqual(transfer.result(), payload)
                    for direction in ("upstream", "downstream"):
                        stats = network.stats()["players"][role][direction]
                        self.assertEqual(stats["bytes"], len(payload))
                        self.assertEqual(stats["dropped"], stats["retransmitted"])
                        self.assertEqual(stats["delivered"], stats["packets"])
                        self.assertEqual(stats["attempts"], stats["delivered"] + stats["dropped"])
                        self.assertGreater(stats["recovered"], 0)
            network.verify()

    def test_seeded_retry_in_both_directions(self):
        with MultiplayerNetwork(self.port, ["A"], 10, .5, 43) as network:
            start = time.monotonic()
            self.assertEqual(exchange(network.ports["A"], b"x"), b"x")
            # one initial round trip, then one upstream retry and two downstream retries
            self.assertGreaterEqual(time.monotonic() - start, .075)
            player = network.stats()["players"]["A"]
            self.assertEqual(player["upstream"]["dropped"], 1)
            self.assertEqual(player["downstream"]["dropped"], 2)
            network.verify()

    def test_seeded_bursts_and_jitter_are_independent(self):
        def sequence(stream, **options):
            link = MultiplayerNetwork(self.port, ["A"], 80, 0, 262, **options)
            return list(islice(link._packet_effects(stream), 200))

        settings = dict(jitter_ms=25, burst_rate=.1, burst_length=4)
        packets = sequence("262:A:1:upstream", **settings)
        self.assertEqual(packets, sequence("262:A:1:upstream", **settings))
        for stream in ("262:A:1:downstream", "262:A:2:upstream", "262:B:1:upstream"):
            self.assertNotEqual(packets, sequence(stream, **settings))
        starts = [i for i, (_, _, index) in enumerate(packets) if index == 1]
        self.assertTrue(starts)
        for start in starts:
            group = packets[start:start + 4]
            self.assertEqual([index for _, _, index in group], list(range(1, len(group) + 1)))
        no_jitter = sequence("262:A:1:upstream", burst_rate=.1, burst_length=4)
        self.assertEqual([(s, 0, i) for s, _, i in packets], no_jitter)

    def test_concurrent_bursts_recover_in_order_with_jitter(self):
        with MultiplayerNetwork(self.port, ["A", "B"], 5, .1, 262,
                                jitter_ms=4, burst_rate=.12, burst_length=4) as network:
            payload = bytes(range(256)) * 1024
            with ThreadPoolExecutor(max_workers=2) as executor:
                transfers = [executor.submit(exchange, port, payload) for port in network.ports.values()]
                for transfer in transfers:
                    self.assertEqual(transfer.result(), payload)
            network.verify()
            for player in network.stats()["players"].values():
                for direction in ("upstream", "downstream"):
                    stats = player[direction]
                    self.assertTrue(-4 <= stats["min_jitter_ms"] < 0 < stats["max_jitter_ms"] <= 4)
                    self.assertGreater(stats["bursts_recovered"], 0)
                    self.assertEqual(stats["burst_recovered"], stats["burst_dropped"])
                    self.assertEqual(stats["bursts_recovered"], stats["burst_recovered"] // 4)
                    self.assertGreater(stats["dropped"], stats["burst_dropped"])
                    self.assertEqual(stats["dropped"], stats["retransmitted"])
                    self.assertEqual(stats["packets"], stats["delivered"])

    def test_partial_bursts_cannot_be_combined_across_reconnects(self):
        with MultiplayerNetwork(self.port, ["A"], 1, 0, 262, burst_rate=1, burst_length=2) as network:
            for _ in range(2):
                self.assertEqual(exchange(network.ports["A"], b"x"), b"x")
            with self.assertRaisesRegex(AssertionError, "No complete"):
                network.verify()
        with MultiplayerNetwork(self.port, ["A"], 1, 0, 262, jitter_ms=1) as network:
            self.assertEqual(exchange(network.ports["A"], b"x"), b"x")
            with self.assertRaisesRegex(AssertionError, "variation"):
                network.verify()

    def test_invalid_burst_and_jitter_settings(self):
        for jitter, rate, length in [(-1, 0, 0), (11, 0, 0), (0, -1, 3), (0, 1.01, 3),
                                     (0, .1, 0), (0, 0, 3), (0, .1, 1), (0, .1, 2.5)]:
            with self.subTest(jitter=jitter, rate=rate, length=length), self.assertRaises(ValueError):
                MultiplayerNetwork(self.port, ["A"], 10, 0, 1, jitter_ms=jitter,
                                   burst_rate=rate, burst_length=length)

    def test_rejoin_and_short_connections(self):
        with MultiplayerNetwork(self.port, ["B"], 8, 0, 1) as network:
            port = network.ports["B"]
            self.assertEqual(exchange(port, b""), b"")
            self.assertEqual(exchange(port, b"hello"), b"hello")
            self.assertEqual(exchange(port, b"again"), b"again")
            network.verify()
            self.assertEqual(network.stats()["players"]["B"]["connections"], 3)
            self.assertEqual(network.stats()["players"]["B"]["upstream"]["dropped"], 0)

    def test_reset_during_transmission_does_not_poison_rejoin(self):
        with MultiplayerNetwork(self.port, ["B"], 30, 0, 1) as network:
            port = network.ports["B"]
            with socket.create_connection((LOOPBACK, port), timeout=5) as client:
                linger = struct.pack("HH" if os.name == "nt" else "ii", 1, 0)
                client.setsockopt(socket.SOL_SOCKET, socket.SO_LINGER, linger)
                client.sendall(b"old connection")
            self.assertEqual(exchange(port, b"new connection"), b"new connection")
            network.verify()

    def test_unexercised_conditions_fail(self):
        with MultiplayerNetwork(self.port, ["A"], 1, .0001, 7) as network:
            with self.assertRaisesRegex(AssertionError, "traffic"):
                network.verify()
            self.assertEqual(exchange(network.ports["A"], b"x"), b"x")
            with self.assertRaisesRegex(AssertionError, "recovered"):
                network.verify()

    def test_closes_ports_on_failure(self):
        with self.assertRaisesRegex(RuntimeError, "client failed"):
            with MultiplayerNetwork(self.port, ["A"], 100, .1, 1) as network:
                port = network.ports["A"]
                with socket.create_connection((LOOPBACK, port), timeout=5) as client:
                    client.sendall(b"still in flight")
                    raise RuntimeError("client failed")
        with self.assertRaises(OSError):
            socket.create_connection((LOOPBACK, port), timeout=2)


if __name__ == "__main__":
    unittest.main()
