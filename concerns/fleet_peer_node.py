#!/usr/bin/env python3
"""
Nó auxiliar de frota (Wi-Fi LAN / Hotspot — Capacidade 9) para cooperação ao vivo
com o Samsung Galaxy Tab S9 ou outros dispositivos Android na mesma rede local.

Uso:
  python3 concerns/fleet_peer_node.py --node-id Notebook-No2 --skew-ms 12420
  python3 concerns/fleet_peer_node.py --node-id Notebook-No2 --skew-ms 12420 --peer-ip 192.168.1.42
  python3 concerns/fleet_peer_node.py --node-id Notebook-No3 --skew-ms -8650 --send-test-pothole
"""

import argparse
import json
import socket
import sys
import threading
import time


def now_ms(skew_ms: int) -> int:
    return int(time.time() * 1000) + skew_ms


def detect_local_ipv4() -> str | None:
    for probe_ip in ("192.168.1.1", "10.0.0.1", "8.8.8.8"):
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        try:
            s.connect((probe_ip, 80))
            ip = s.getsockname()[0]
            if ip and not ip.startswith("127."):
                return ip
        except OSError:
            continue
        finally:
            s.close()
    return None


def parse_peer_target(spec: str, default_port: int) -> tuple[str, int]:
    spec = spec.strip()
    if ":" in spec:
        host, port_s = spec.rsplit(":", 1)
        return host.strip(), int(port_s.strip())
    return spec, default_port


def main():
    parser = argparse.ArgumentParser(description="Nó par UDP offline para frota multi-nó GAT108")
    parser.add_argument("--node-id", default="Peer-Notebook-02")
    parser.add_argument("--port", type=int, default=45678)
    parser.add_argument("--skew-ms", type=int, default=12420, help="Deriva simulada de relógio em ms")
    parser.add_argument("--broadcast", default="255.255.255.255")
    parser.add_argument(
        "--peer-ip",
        action="append",
        default=[],
        help="IP (ou IP:PORTA) de um dispositivo Android na LAN (pode repetir a flag)",
    )
    parser.add_argument(
        "--send-test-pothole",
        action="store_true",
        help="Envia um buraco de teste automaticamente após concluir o primeiro sync SNTP",
    )
    parser.add_argument(
        "--sync-wait",
        type=float,
        default=8.0,
        help="Tempo máximo (s) aguardando sync SNTP antes de enviar --send-test-pothole",
    )
    parser.add_argument(
        "--no-interactive",
        action="store_true",
        help="Desativa comandos interativos pelo teclado",
    )
    parser.add_argument("--lat", type=float, default=-21.23258)
    parser.add_argument("--lon", type=float, default=-44.99531)
    args = parser.parse_args()

    local_ip = detect_local_ipv4()
    base_targets: list[tuple[str, int]] = [(args.broadcast, args.port)]
    if args.broadcast == "255.255.255.255" and local_ip and local_ip.count(".") == 3:
        subnet_bcast = ".".join(local_ip.split(".")[:3] + ["255"])
        if (subnet_bcast, args.port) not in base_targets:
            base_targets.append((subnet_bcast, args.port))
    for peer_spec in args.peer_ip:
        target = parse_peer_target(peer_spec, args.port)
        if target not in base_targets:
            base_targets.append(target)

    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
    sock.bind(("", args.port))
    sock.settimeout(1.0)

    peers_lock = threading.Lock()
    discovered_peers: dict[str, tuple[str, int]] = {}
    synced_peers: set[str] = set()
    sync_ready = threading.Event()
    stop_event = threading.Event()

    def send_to_all(payload: dict):
        data = json.dumps(payload).encode("utf-8")
        targets = list(base_targets)
        with peers_lock:
            for ep in discovered_peers.values():
                if ep not in targets:
                    targets.append(ep)
        for host, port in targets:
            try:
                sock.sendto(data, (host, port))
            except OSError:
                pass

    def send_hello():
        send_to_all({
            "type": "HELLO",
            "node_id": args.node_id,
            "port": args.port,
            "ts": now_ms(args.skew_ms),
        })

    def send_pothole():
        obs = {
            "type": "OBS",
            "obs_id": f"{args.node_id}-{int(time.time() * 1000)}",
            "node_id": args.node_id,
            "port": args.port,
            "raw_ts": now_ms(args.skew_ms),
            "lat": args.lat,
            "lon": args.lon,
            "gps_acc": 3.5,
            "peak_az": 15.6,
            "chi2": 92.4,
            "severity": "HIGH",
        }
        send_to_all(obs)
        with peers_lock:
            n_peers = len(discovered_peers)
            n_synced = len(synced_peers)
        print(
            f"[{args.node_id}] Buraco enviado! (obs_id={obs['obs_id']}, "
            f"lat={args.lat:.5f}, lon={args.lon:.5f}, pares={n_peers}, sincronizados={n_synced})"
        )

    print(
        f"[{args.node_id}] Escutando UDP :{args.port} | "
        f"IP local: {local_ip or 'desconhecido'} | deriva={args.skew_ms:+d} ms"
    )
    print(f"[{args.node_id}] Destinos iniciais: {', '.join(f'{h}:{p}' for h, p in base_targets)}")
    if sys.stdin.isatty() and not args.no_interactive:
        print(f"[{args.node_id}] Comandos: [Enter] enviar buraco | 'h' enviar HELLO | 'q' sair")

    def rx_loop():
        while not stop_event.is_set():
            try:
                data, addr = sock.recvfrom(4096)
                msg = json.loads(data.decode("utf-8"))
                sender = msg.get("node_id", "")
                if not sender or sender == args.node_id:
                    continue
                mtype = msg.get("type", "")
                reply_port = int(msg.get("port", addr[1]))
                with peers_lock:
                    is_new = sender not in discovered_peers
                    discovered_peers[sender] = (addr[0], reply_port)
                if mtype == "HELLO":
                    tag = "NOVO PAR" if is_new else "HELLO"
                    print(f"[{args.node_id}] {tag} de {sender} ({addr[0]}:{reply_port})")
                elif mtype == "SYNC_REQ":
                    t1 = now_ms(args.skew_ms)
                    t0 = int(msg.get("t0", 0))
                    t2 = now_ms(args.skew_ms)
                    resp = json.dumps({
                        "type": "SYNC_RESP",
                        "node_id": args.node_id,
                        "port": args.port,
                        "t0": t0,
                        "t1": t1,
                        "t2": t2,
                    }).encode("utf-8")
                    sock.sendto(resp, (addr[0], reply_port))
                    with peers_lock:
                        synced_peers.add(sender)
                    sync_ready.set()
                    print(f"[{args.node_id}] SYNC_RESP enviado para {sender} ({addr[0]}:{reply_port}, t1={t1})")
                elif mtype == "OBS":
                    print(
                        f"[{args.node_id}] OBS recebida de {sender} ({addr[0]}): "
                        f"sev={msg.get('severity')} az={msg.get('peak_az')} chi2={msg.get('chi2')} "
                        f"pos=({msg.get('lat')}, {msg.get('lon')})"
                    )
            except socket.timeout:
                continue
            except Exception as e:
                if not stop_event.is_set():
                    print(f"[{args.node_id}] Erro RX: {e}")

    def beacon_loop():
        while not stop_event.is_set():
            send_hello()
            stop_event.wait(2.0)

    rx_thread = threading.Thread(target=rx_loop, daemon=True)
    beacon_thread = threading.Thread(target=beacon_loop, daemon=True)
    rx_thread.start()
    beacon_thread.start()

    if args.send_test_pothole:
        def delayed_test_pothole():
            print(f"[{args.node_id}] Aguardando sync SNTP (até {args.sync_wait:.1f}s) antes de enviar buraco...")
            got_sync = sync_ready.wait(timeout=args.sync_wait)
            if got_sync:
                time.sleep(0.5)
            else:
                print(f"[{args.node_id}] Aviso: nenhum SYNC_REQ recebido em {args.sync_wait:.1f}s; enviando mesmo assim.")
            if not stop_event.is_set():
                send_pothole()

        threading.Thread(target=delayed_test_pothole, daemon=True).start()

    try:
        if sys.stdin.isatty() and not args.no_interactive:
            while not stop_event.is_set():
                line = input()
                cmd = line.strip().lower()
                if cmd in ("q", "quit", "exit"):
                    break
                elif cmd == "h":
                    send_hello()
                    print(f"[{args.node_id}] HELLO enviado manualmente.")
                else:
                    send_pothole()
        else:
            while not stop_event.is_set():
                time.sleep(0.5)
    except (KeyboardInterrupt, EOFError):
        pass
    finally:
        stop_event.set()
        sock.close()
        print("Encerrado.")


if __name__ == "__main__":
    main()
