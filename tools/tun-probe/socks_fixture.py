#!/usr/bin/env python3
"""Loopback-only SOCKS5 fixture: two documentation targets map to local TCP/UDP echoes.
Run: python tools/tun-probe/socks_fixture.py --port 19080 --echo-port 18777
Emulator SOCKS endpoint is 10.0.2.2:19080. No VPN/device configuration is changed.
Only no-auth CONNECT / UDP ASSOCIATE. Echo targets/port and synthetic UDP DNS
223.5.5.5:53 for tun-fixture.invalid A/AAAA only; everything else is denied.
No name resolution or outbound network forwarding is ever performed.
"""
import argparse
import ipaddress
import json
import select
import socket
import socketserver
import struct
import threading
import time

# Avoid mihomo's 198.18.0.0/16 fake-IP pool.
TARGETS = {'192.0.2.2', '2001:db8::2'}
DNS_SERVER = '223.5.5.5'
DNS_NAME = b'\x0btun-fixture\x07invalid\x00'
LOCK = threading.Lock()


def dns_response(query):
    """Synthetic UDP DNS only; never resolves or forwards a name to any network."""
    if len(query) < 12:
        raise ValueError('short DNS query')
    ident, flags, qd, an, ns, ar = struct.unpack('!6H', query[:12])
    # Accept only a single standard IN question, no EDNS/additional records,
    # compression, trailing payload, response/opcode bits or unknown flags.
    if flags & ~0x0100 or (qd, an, ns, ar) != (1, 0, 0, 0):
        raise ValueError('unsupported DNS header')
    if len(query) != 12 + len(DNS_NAME) + 4 or query[12:-4] != DNS_NAME:
        raise ValueError('DNS name not allowlisted')
    kind, qclass = struct.unpack('!HH', query[-4:])
    if kind not in (1, 28) or qclass != 1:
        raise ValueError('DNS type/class not allowlisted')
    answer = socket.inet_pton(socket.AF_INET if kind == 1 else socket.AF_INET6,
                              '192.0.2.2' if kind == 1 else '2001:db8::2')
    return (struct.pack('!6H', ident, 0x8080 | flags, 1, 1, 0, 0) + query[12:]
            + struct.pack('!HHHIH', 0xc00c, kind, 1, 0, len(answer)) + answer)


def log(event, **fields):
    with LOCK:
        print(json.dumps(dict(time=time.time(), event=event, **fields)), flush=True)


def exact(sock, count):
    data = b''
    while len(data) < count:
        part = sock.recv(count - len(data))
        if not part:
            raise EOFError('SOCKS peer closed')
        data += part
    return data


def address(read, atyp):
    if atyp == 1:
        host = socket.inet_ntop(socket.AF_INET, read(4))
    elif atyp == 4:
        host = socket.inet_ntop(socket.AF_INET6, read(16))
    elif atyp == 3:
        host = read(read(1)[0]).decode('ascii')
    else:
        raise ValueError('unsupported ATYP')
    return host, struct.unpack('!H', read(2))[0]


def allowed(host, port, expected):
    try:
        return str(ipaddress.ip_address(host)) in TARGETS and port == expected
    except ValueError:
        return False


def nonce(data):
    return data.decode('utf-8', errors='replace')[:256]


class TCPServer(socketserver.ThreadingTCPServer):
    allow_reuse_address = True
    daemon_threads = True


class UDPServer(socketserver.ThreadingUDPServer):
    allow_reuse_address = True
    daemon_threads = True


class TCPEcho(socketserver.BaseRequestHandler):
    def handle(self):
        self.request.settimeout(15)
        try:
            while True:
                data = self.request.recv(65535)
                if not data:
                    return
                self.request.sendall(data)
                log('tcp_echo', bytes=len(data), nonce=nonce(data))
        except (OSError, TimeoutError):
            return


class UDPEcho(socketserver.BaseRequestHandler):
    def handle(self):
        data, sock = self.request
        sock.sendto(data, self.client_address)
        log('udp_echo', bytes=len(data), nonce=nonce(data))


class Socks(socketserver.BaseRequestHandler):
    def reply(self, code, port=0, host='127.0.0.1'):
        self.request.sendall(b'\x05' + bytes([code]) + b'\x00\x01' + socket.inet_aton(host) + struct.pack('!H', port))

    def handle(self):
        client = self.request
        client.settimeout(15)
        try:
            version, count = exact(client, 2)
            methods = exact(client, count)
            if version != 5 or 0 not in methods:
                client.sendall(b'\x05\xff')
                return
            client.sendall(b'\x05\x00')
            version, command, reserved, atyp = exact(client, 4)
            host, port = address(lambda n: exact(client, n), atyp)
            if version != 5 or reserved != 0:
                self.reply(1)
                return
            log('socks_request', command=command, atyp=atyp, target=host, port=port, peer=self.client_address)
            if command == 1:
                self.connect(host, port)
            elif command == 3:
                self.associate()
            else:
                self.reply(7)
        except (OSError, EOFError, ValueError) as error:
            log('socks_error', error=str(error))

    def connect(self, host, port):
        if not allowed(host, port, self.server.echo_port):
            self.reply(2)
            log('deny', protocol='tcp', target=host, port=port)
            return
        with socket.create_connection(('127.0.0.1', self.server.echo_port), timeout=5) as upstream:
            self.reply(0, upstream.getsockname()[1])
            log('connect_mapped', target=host, port=port, local='127.0.0.1')
            sockets = [self.request, upstream]
            while True:
                readable, _, _ = select.select(sockets, [], [], 15)
                if not readable:
                    return
                for source in readable:
                    data = source.recv(65535)
                    if not data:
                        return
                    destination = upstream if source is self.request else self.request
                    destination.sendall(data)
                    if source is self.request:
                        log('tcp_forward', target=host, bytes=len(data), nonce=nonce(data))

    def associate(self):
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as relay, socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as upstream:
            relay.bind(('127.0.0.1', 0))
            upstream.connect(('127.0.0.1', self.server.echo_port))
            upstream.settimeout(2)
            # BND.ADDR is reachable from emulator; listener itself remains loopback-only.
            self.reply(0, relay.getsockname()[1], self.server.advertise)
            log('udp_associate', relay_port=relay.getsockname()[1], advertise=self.server.advertise)
            peer = None
            while True:
                readable, _, _ = select.select([self.request, relay], [], [], 30)
                if not readable:
                    continue
                if self.request in readable:
                    if not self.request.recv(1):
                        return
                    return
                if relay in readable:
                    packet, sender = relay.recvfrom(65535)
                    if sender[0] != self.client_address[0] or (peer is not None and sender != peer):
                        log('udp_deny_peer', peer=sender)
                        continue
                    try:
                        if len(packet) < 4 or packet[:3] != b'\x00\x00\x00':
                            raise ValueError('invalid UDP reserved bytes or unsupported FRAG')
                        offset = 4
                        def read(n):
                            nonlocal offset
                            data = packet[offset:offset+n]
                            offset += n
                            if len(data) != n:
                                raise ValueError('short UDP header')
                            return data
                        host, port = address(read, packet[3])
                        payload = packet[offset:]
                        if host == DNS_SERVER and port == 53:
                            echo = dns_response(payload)
                            peer = sender
                            relay.sendto(packet[:offset] + echo, sender)
                            log('dns_fixture_reply', evidence='raw_udp_dns', target=host, port=port,
                                domain='tun-fixture.invalid', qtype=struct.unpack('!H', payload[-4:-2])[0],
                                transaction_id=struct.unpack('!H', payload[:2])[0])
                            continue
                        if not allowed(host, port, self.server.echo_port):
                            log('deny', protocol='udp', target=host, port=port)
                            continue
                        peer = sender
                        upstream.send(payload)
                        echo = upstream.recv(65535)
                        relay.sendto(packet[:offset] + echo, sender)
                        log('udp_forward', atyp=packet[3], target=host, port=port, bytes=len(payload), nonce=nonce(payload))
                    except (OSError, ValueError, IndexError, UnicodeError) as error:
                        log('udp_error', error=str(error))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--port', type=int, default=19080)
    parser.add_argument('--echo-port', type=int, default=18777)
    parser.add_argument('--advertise', choices=['10.0.2.2', '127.0.0.1'], default='10.0.2.2', help='SOCKS UDP reply address; use 127.0.0.1 for host tests')
    args = parser.parse_args()
    servers = []
    try:
        for server_type, handler, port in [(TCPServer, TCPEcho, args.echo_port), (UDPServer, UDPEcho, args.echo_port), (TCPServer, Socks, args.port)]:
            server = server_type(('127.0.0.1', port), handler)
            server.echo_port = args.echo_port
            server.advertise = args.advertise
            servers.append(server)
        for server in servers:
            threading.Thread(target=server.serve_forever, daemon=True).start()
        log('ready', bind='127.0.0.1', socks_port=args.port, echo_port=args.echo_port, targets=sorted(TARGETS), udp_advertise=args.advertise)
        threading.Event().wait()
    except KeyboardInterrupt:
        log('stopping')
    finally:
        for server in servers:
            server.shutdown()
            server.server_close()


if __name__ == '__main__':
    main()
