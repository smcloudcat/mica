#!/usr/bin/env python3
"""Host-only deterministic fixture tests. Never installs APK or changes a device."""
import importlib.util
from pathlib import Path
import socket
import struct
import sys
import threading
import unittest

sys.dont_write_bytecode = True
spec = importlib.util.spec_from_file_location('fixture', Path(__file__).with_name('socks_fixture.py'))
f = importlib.util.module_from_spec(spec)
spec.loader.exec_module(f)


class FixtureTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tcp = f.TCPServer(('127.0.0.1', 0), f.TCPEcho)
        cls.port = cls.tcp.server_address[1]
        cls.udp = f.UDPServer(('127.0.0.1', cls.port), f.UDPEcho)
        cls.socks = f.TCPServer(('127.0.0.1', 0), f.Socks)
        cls.socks.echo_port = cls.port
        cls.socks.advertise = '127.0.0.1'
        cls.servers = [cls.tcp, cls.udp, cls.socks]
        for server in cls.servers:
            threading.Thread(target=server.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        for server in cls.servers:
            server.shutdown()
            server.server_close()

    def handshake(self):
        client = socket.create_connection(self.socks.server_address, timeout=3)
        client.sendall(b'\x05\x01\x00')
        self.assertEqual(f.exact(client, 2), b'\x05\x00')
        return client

    def header(self, host, port):
        family = socket.AF_INET6 if ':' in host else socket.AF_INET
        return bytes([4 if family == socket.AF_INET6 else 1]) + socket.inet_pton(family, host) + struct.pack('!H', port)

    def test_four_documentation_echo_probes(self):
        for host in sorted(f.TARGETS):
            with self.subTest(protocol='tcp', target=host), self.handshake() as client:
                client.sendall(b'\x05\x01\x00' + self.header(host, self.port))
                self.assertEqual(f.exact(client, 10)[:2], b'\x05\x00')
                payload = ('host-test/tcp/' + host).encode()
                client.sendall(payload)
                self.assertEqual(f.exact(client, len(payload)), payload)
            with self.subTest(protocol='udp', target=host), self.handshake() as client, socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as udp:
                client.sendall(b'\x05\x03\x00' + self.header('0.0.0.0', 0))
                reply = f.exact(client, 10)
                self.assertEqual(reply[:2], b'\x05\x00')
                relay = (socket.inet_ntoa(reply[4:8]), struct.unpack('!H', reply[8:])[0])
                udp.settimeout(3)
                packet = b'\x00\x00\x00' + self.header(host, self.port) + ('host-test/udp/' + host).encode()
                udp.sendto(packet, relay)
                self.assertEqual(udp.recvfrom(65535)[0], packet)

    def test_deny_other_destination_and_port(self):
        for host, port in [('127.0.0.1', self.port), ('192.0.2.2', self.port + 1)]:
            with self.handshake() as client:
                client.sendall(b'\x05\x01\x00' + self.header(host, port))
                self.assertEqual(f.exact(client, 10)[:2], b'\x05\x02')

    def dns_query(self, kind=1, name=None):
        return struct.pack('!6H', 0x7139, 0x0100, 1, 0, 0, 0) + (f.DNS_NAME if name is None else name) + struct.pack('!HH', kind, 1)

    def test_dns_exact_answers(self):
        for kind, host in [(1, '192.0.2.2'), (28, '2001:db8::2')]:
            query = self.dns_query(kind)
            answer = f.dns_response(query)
            packed = socket.inet_pton(socket.AF_INET if kind == 1 else socket.AF_INET6, host)
            self.assertEqual(answer[:12], struct.pack('!6H', 0x7139, 0x8180, 1, 1, 0, 0))
            self.assertEqual(answer[12:len(query)], query[12:])
            self.assertEqual(answer[len(query):], struct.pack('!HHHIH', 0xc00c, kind, 1, 0, len(packed)) + packed)

    def test_dns_rejects_other_names_and_malformed_queries(self):
        query = self.dns_query()
        bad = [b'', query[:11], query[:-1], query + b'junk',
               self.dns_query(name=b'\x07example\x03com\x00'),
               self.dns_query(name=b'\xc0\x0c'), self.dns_query(255),
               query[:2] + b'\x81\x00' + query[4:],
               query[:4] + b'\x00\x02' + query[6:],
               query[:10] + b'\x00\x01' + query[12:],
               query[:-2] + b'\x00\x03']
        for payload in bad:
            with self.subTest(payload=payload), self.assertRaises(ValueError):
                f.dns_response(payload)

    def test_dns_udp_allowlist_and_denials(self):
        with self.handshake() as client, socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as udp:
            client.sendall(b'\x05\x03\x00' + self.header('0.0.0.0', 0))
            reply = f.exact(client, 10)
            relay = (socket.inet_ntoa(reply[4:8]), struct.unpack('!H', reply[8:])[0])
            udp.settimeout(0.15)
            for kind in [1, 28]:
                query = self.dns_query(kind)
                header = b'\x00\x00\x00' + self.header(f.DNS_SERVER, 53)
                udp.sendto(header + query, relay)
                self.assertEqual(udp.recvfrom(65535)[0], header + f.dns_response(query))
            for host, port, query in [
                    (f.DNS_SERVER, 54, self.dns_query()),
                    ('192.0.2.2', 53, self.dns_query()),
                    ('8.8.8.8', 53, self.dns_query()),
                    (f.DNS_SERVER, 53, self.dns_query(name=b'\x07example\x03com\x00')),
                    (f.DNS_SERVER, 53, self.dns_query(name=b'\xc0\x0c'))]:
                with self.subTest(host=host, port=port, query=query):
                    udp.sendto(b'\x00\x00\x00' + self.header(host, port) + query, relay)
                    with self.assertRaises(socket.timeout):
                        udp.recvfrom(65535)
        with self.handshake() as client:
            client.sendall(b'\x05\x01\x00' + self.header(f.DNS_SERVER, 53))
            self.assertEqual(f.exact(client, 10)[:2], b'\x05\x02')

    def test_no_auth_only(self):
        with socket.create_connection(self.socks.server_address, timeout=3) as client:
            client.sendall(b'\x05\x01\x02')
            self.assertEqual(f.exact(client, 2), b'\x05\xff')


if __name__ == '__main__':
    unittest.main(verbosity=2)
