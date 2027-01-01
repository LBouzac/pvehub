"""Tests rapides : python3 app/test_server.py (non inclus dans l'installeur)."""
import importlib.util
import os

os.environ.setdefault("PVE_URL", "http://x")
os.environ.setdefault("PVE_TOKEN", "t")
spec = importlib.util.spec_from_file_location("server", os.path.join(os.path.dirname(__file__), "server.py"))
srv = importlib.util.module_from_spec(spec)
spec.loader.exec_module(srv)

# ss -Htln (Debian) : localhost, ::1 et le résolveur systemd sont ignorés
SS = """LISTEN 0 4096 0.0.0.0:8123 0.0.0.0:*
LISTEN 0 128 127.0.0.1:5432 0.0.0.0:*
LISTEN 0 128 [::]:22 [::]:*
LISTEN 0 511 [::1]:6000 [::]:*
LISTEN 0 511 *:80 *:*
LISTEN 0 4096 127.0.0.53%lo:53 0.0.0.0:*"""
assert srv.parse_ports(SS) == {8123, 22, 80}, srv.parse_ports(SS)

# netstat -tln (busybox, Alpine)
NS = """Active Internet connections (only servers)
Proto Recv-Q Send-Q Local Address           Foreign Address         State
tcp        0      0 0.0.0.0:8080            0.0.0.0:*               LISTEN
tcp        0      0 :::9000                 :::*                    LISTEN
tcp        0      0 127.0.0.1:3000          0.0.0.0:*               LISTEN"""
assert srv.parse_ports(NS) == {8080, 9000}, srv.parse_ports(NS)

# ss -Htlnp / netstat -tlnp : nom du programme, et apps déduites (Docker, programmes connus, génériques, système ignoré)
SSP = """LISTEN 0 4096 0.0.0.0:8096 0.0.0.0:* users:(("jellyfin",pid=90,fd=12))
LISTEN 0 128 0.0.0.0:22 0.0.0.0:* users:(("sshd",pid=1,fd=3))
LISTEN 0 4096 0.0.0.0:8989 0.0.0.0:* users:(("docker-proxy",pid=5,fd=4))
LISTEN 0 511 0.0.0.0:3000 0.0.0.0:* users:(("node",pid=7,fd=20))
LISTEN 0 511 0.0.0.0:1883 0.0.0.0:* users:(("mosquitto",pid=8,fd=5))
LISTEN 0 511 0.0.0.0:7777 0.0.0.0:* users:(("python3",pid=9,fd=5))"""
L = srv.parse_listen(SSP)
assert L == {8096: "jellyfin", 22: "sshd", 8989: "docker-proxy", 3000: "node", 1883: "mosquitto", 7777: "python3"}, L
assert srv.parse_listen("tcp        0      0 0.0.0.0:8080            0.0.0.0:*               LISTEN      55/caddy") == {8080: "caddy"}
D = srv.parse_docker("lscr.io/linuxserver/sonarr:latest|sonarr|0.0.0.0:8989->8989/tcp, :::8989->8989/tcp\nkoenkk/zigbee2mqtt|z2m|")
assert D == [("lscr.io/linuxserver/sonarr:latest", "sonarr", {8989}), ("koenkk/zigbee2mqtt", "z2m", set())], D
A = {a["name"]: (a["icon"], sorted(a["ports"])) for a in srv.guest_apps("media", L, D)}
assert A == {"Sonarr": ("sonarr", [8989]), "Zigbee2mqtt": ("zigbee2mqtt", []), "Jellyfin": ("jellyfin", [8096]),
             "Mosquitto": ("mosquitto", [1883]), "media": ("media", [3000, 7777])}, A

for bad in ("javascript:alert(1)", "ftp://x", "http://", "x" * 400):
    try:
        srv.clean_url(bad)
        raise AssertionError(bad)
    except srv.ApiError:
        pass
assert srv.clean_url(" http://192.168.1.1 ") == "http://192.168.1.1"
# is_up : un port qui ne parle pas HTTP ne doit jamais faire planter la page (bug « Erreur interne »)
import socket, threading
REAL_THREAD = threading.Thread
def _fake_tcp(reply):
    s = socket.socket(); s.bind(("127.0.0.1", 0)); s.listen()
    def serve():
        while True:
            c, _ = s.accept(); c.recv(200); c.sendall(reply); c.close()
    threading.Thread(target=serve, daemon=True).start()
    return f"http://127.0.0.1:{s.getsockname()[1]}"
assert srv.is_up(_fake_tcp(b"SSH-2.0-pas-du-http\r\n")) is None
assert srv.is_up(_fake_tcp(b"")) is None or srv.is_up(_fake_tcp(b"")) is False
assert srv.is_up(_fake_tcp(b"HTTP/1.0 401 Unauthorized\r\n\r\n")) is True
assert srv.is_up("http://127.0.0.1:1") is False

# notifications : chiffrement identique au vecteur officiel de la RFC 8291 (annexe A)
if srv.PUSH_OK:
    from cryptography.hazmat.primitives.asymmetric import ec
    eph = ec.derive_private_key(int.from_bytes(srv.unb64u("yfWPiYE-n46HLnH0KqZOF1fJJU3MYrct3AELtAQ-oRw"), "big"), ec.SECP256R1())
    out = srv.encrypt_push(b"When I grow up, I want to be a watermelon",
                           "BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4",
                           "BTBZMqHH6r4Tts7J_aSIgg", salt=srv.unb64u("DGv6ra1nlYgDCS1FRnbzlw"), eph=eph)
    assert srv.b64u(out) == ("DGv6ra1nlYgDCS1FRnbzlwAAEABBBP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A_"
                             "yl95bQpu6cVPTpK4Mqgkf1CXztLVBSt2Ks3oZwbuwXPXLWyouBWLVWGNWQexSgSxsj_Qulcy4a-fN")
    # jeton ES256 (VAPID et APNs) : signature vérifiable avec la clé publique, en-tête complété
    from cryptography.hazmat.primitives import hashes
    from cryptography.hazmat.primitives.asymmetric.utils import encode_dss_signature
    k = ec.generate_private_key(ec.SECP256R1())
    jwt = srv.es256_jwt({"kid": "ABC"}, {"iss": "TEAM"}, k)
    h, c, sig = jwt.split(".")
    assert srv.json.loads(srv.unb64u(h)) == {"typ": "JWT", "alg": "ES256", "kid": "ABC"}
    raw = srv.unb64u(sig)
    k.public_key().verify(encode_dss_signature(int.from_bytes(raw[:32], "big"), int.from_bytes(raw[32:], "big")),
                          (h + "." + c).encode(), ec.ECDSA(hashes.SHA256()))
else:
    print("(cryptography absent : test des notifications ignoré)")

# alertes : machine arrêtée sans demande, arrêts volontaires ignorés
NOW = 1_800_000_000
G = lambda vmid, st, t="lxc": {"id": f"{t}/{vmid}", "vmid": vmid, "type": t, "status": st, "name": f"m{vmid}"}
prev = {"lxc/101": "running", "lxc/102": "running", "qemu/103": "running", "lxc/104": "stopped"}
now_g = [G(101, "stopped"), G(102, "stopped"), G(103, "stopped", "qemu"), G(104, "stopped")]
tasks = [{"type": "vzshutdown", "id": "102", "starttime": NOW - 60, "endtime": NOW - 50, "status": "OK"},
         {"type": "qmstop", "id": "103", "starttime": NOW - 3600, "endtime": NOW - 3590, "status": "OK"}]  # trop ancien
al = srv.check_stopped(prev, now_g, tasks, NOW)
assert [a[2] for a in al] == ["/#g=lxc/101", "/#g=qemu/103"], al            # 102 arrêtée volontairement, 104 l'était déjà
assert srv.check_stopped(prev, now_g, tasks + [{"type": "vzdump", "id": "", "starttime": NOW - 100}], NOW) == []  # sauvegarde en cours

# alertes : disque — franchissement, pas de répétition avant 24 h, réarmement sous le seuil - 5
alerted = {}
items = [("st:pve:local", "Le stockage local", 92, 100), ("node:pve", "Le disque système de pve", 50, 100)]
assert len(srv.check_disk(items, 90, alerted, NOW)) == 1 and "st:pve:local" in alerted
assert srv.check_disk(items, 90, alerted, NOW + 3600) == []
assert len(srv.check_disk(items, 90, alerted, NOW + 90000)) == 1
srv.check_disk([("st:pve:local", "x", 80, 100)], 90, alerted, NOW + 90001)
assert "st:pve:local" not in alerted

# alertes : sauvegardes en échec depuis le dernier passage, une seule fois
t2 = [{"type": "vzdump", "id": "101", "starttime": NOW - 200, "endtime": NOW - 100, "status": "job errors"},
      {"type": "vzdump", "id": "", "starttime": NOW - 900, "endtime": NOW - 800, "status": "OK"}]
al, since = srv.check_failed_backups(t2, NOW - 1000)
assert len(al) == 1 and since == NOW - 100
assert srv.check_failed_backups(t2, since)[0] == []

rows = [{"vmid": 1, "name": "a", "planned": True, "last": {"ctime": NOW - 86400}},
        {"vmid": 2, "name": "b", "planned": True, "last": {"ctime": NOW - 9 * 86400}},
        {"vmid": 3, "name": "c", "planned": True, "last": None},
        {"vmid": 4, "name": "d", "planned": False, "last": None}]   # pas planifiée : on ne harcèle pas
al = srv.check_late_backups(rows, NOW)
assert len(al) == 1 and "b, c" in al[0][1] and "d" not in al[0][1].split(":")[1], al
assert srv.check_late_backups(rows[:1], NOW) == []

# Tailscale de l'hôte : retrouver l'adresse qui redirige vers ce conteneur
SERVE = {"TCP": {"443": {"HTTPS": True}, "8443": {"HTTPS": True}},
         "Web": {"host-005.tail1234.ts.net:443": {"Handlers": {"/": {"Proxy": "https+insecure://127.0.0.1:8006"}}},
                 "host-005.tail1234.ts.net:8443": {"Handlers": {"/": {"Proxy": "http://192.168.1.50:8080"}}}}}
assert srv.serve_url_for(SERVE, "192.168.1.50", 8080) == "https://host-005.tail1234.ts.net:8443"
SERVE["Web"]["host-005.tail1234.ts.net:443"]["Handlers"]["/"]["Proxy"] = "http://192.168.1.50:8080"
assert srv.serve_url_for(SERVE, "192.168.1.50", 8080) == "https://host-005.tail1234.ts.net"
assert srv.serve_url_for(SERVE, "192.168.1.99", 8080) is None and srv.serve_url_for({}, "x") is None

# sauvegardes planifiées : quelle machine est couverte par quel job
assert srv.job_covers({"all": 1, "exclude": "104,105"}, 101) and not srv.job_covers({"all": 1, "exclude": "104,105"}, 104)
assert srv.job_covers({"vmid": "100,101"}, 101) and not srv.job_covers({"vmid": "100,1010"}, 101)
assert not srv.job_covers({"all": 1, "enabled": 0}, 101)

# crontab : tâches actives/désactivées, commentaires et variables conservés
CRON = """# m h  dom mon dow   command
SHELL=/bin/bash
*/5 * * * * /usr/local/bin/check.sh > /dev/null 2>&1
#0 3 * * 1-5 apt update
# Rappel : sauvegarde le dimanche
@reboot   /root/start.sh
30 2 1 jan,jul * echo semestre"""
jobs = [e for e in srv.parse_cron(CRON) if e["job"]]
assert [(e["i"], e["enabled"], e["sched"], e["cmd"]) for e in jobs] == [
    (2, True, "*/5 * * * *", "/usr/local/bin/check.sh > /dev/null 2>&1"),
    (3, False, "0 3 * * 1-5", "apt update"),
    (5, True, "@reboot", "/root/start.sh"),
    (6, True, "30 2 1 jan,jul *", "echo semestre")], jobs
for ok in ("0 3 * * *", "*/15 * * * *", "@daily", "0 0 1 1 sun"):
    assert srv.RE_CRON_SCHED.match(ok), ok
for bad in ("0 3 * *", "m h dom mon dow", "@hier", "0 3 * * * *", "0 3 * * $(id)"):
    assert not srv.RE_CRON_SCHED.match(bad), bad
# store : en-tête d'un script communautaire (variables simples ou indentées selon l'OS choisi)
HDR = '''#!/usr/bin/env bash
# Source: https://jellyfin.org/
APP="Jellyfin"
var_tags="${var_tags:-media;arr}"
var_cpu="${var_cpu:-2}"
if [[ "${var_os:-}" == "alpine" ]]; then
  var_ram="${var_ram:-256}"
  var_disk="${var_disk:-1}"
fi
'''
it = srv.parse_cs_header("jellyfin", HDR)
assert it == {"id": "jellyfin", "name": "Jellyfin", "tags": ["media", "arr"], "cpu": 2, "ram": 256, "disk": 1,
              "os": "", "site": "https://jellyfin.org/"}, it
assert srv.parse_cs_header("x", "#!/bin/bash\necho rien") is None
assert not srv.RE_SLUG.match("jellyfin; rm -rf /") and srv.RE_SLUG.match("home-assistant")
# store : apps du créateur (leur script s'installe comme un script communautaire, depuis son URL)
r = srv.r_store({"source": "createur"})
assert [a["id"] for a in r["items"]] == ["losint"] and all("script" not in a for a in r["items"]), r
lances, vrai_thread, exec_avant = [], srv.threading.Thread, srv.EXEC_ENABLED
srv.threading.Thread = lambda target, args, daemon: lances.append(args) or type("T", (), {"start": lambda self: None})()
DEMANDE = {"source": "createur", "id": "losint", "node": "pve", "storage": "local-lvm", "tstorage": "local", "bridge": "vmbr0"}
for exec_on, attendu in ((False, 403), (True, None)):
    srv.EXEC_ENABLED = exec_on
    try:
        srv.r_store_install(dict(DEMANDE))
        assert attendu is None, "installé sans la section Commandes"
    except srv.ApiError as e:
        assert e.status == attendu, e.status
assert lances[-1][1:] == ("community", "losint", "local-lvm", "local", "vmbr0",
                          "https://raw.githubusercontent.com/LBouzac/LOSINT/main/install.sh"), lances
try:
    srv.r_store_install({**DEMANDE, "id": "inconnue"}); raise AssertionError("app inconnue installée")
except srv.ApiError as e:
    assert e.status == 404
srv.threading.Thread, srv.EXEC_ENABLED = vrai_thread, exec_avant
cmds, vrai_ssh = [], srv.run_ssh_stream
srv.run_ssh_stream = lambda cmd, cb, timeout: cmds.append(cmd) or 0
srv.install_community({"log": []}, "losint", "zfs", "nas", "vmbr1", "https://exemple.test/install.sh")
assert 'curl -fsSL https://exemple.test/install.sh' in cmds[-1] and "var_container_storage=zfs" in cmds[-1] and "var_brg=vmbr1" in cmds[-1], cmds
srv.install_community({"log": []}, "jellyfin", "zfs", "nas", "vmbr1")
assert "community-scripts/ProxmoxVE/main/ct/jellyfin.sh" in cmds[-1], cmds   # sans URL : script communautaire, comme avant
# réglages obligatoires : annoncés par le catalogue, refusés s'ils manquent, transmis tels quels au script, absents du journal
import re, subprocess
catalogue_avant, srv.CATALOG_FILE = srv.CATALOG_FILE, os.path.join(__import__("tempfile").mkdtemp(), "catalog.json")
srv.write_json(srv.CATALOG_FILE, {"at": int(srv.time.time()), "items": [{"id": "opencloud", "name": "OpenCloud"}, {"id": "jellyfin", "name": "Jellyfin"}]})
vrai_pve, srv.pve = srv.pve, lambda *a, **k: []
par_id = {i["id"]: i for i in srv.r_store({"source": "community"})["items"]}
srv.pve = vrai_pve
assert len(par_id["opencloud"]["fields"]) == 3 and "fields" not in par_id["jellyfin"], par_id
OC = {f"var_opencloud_{n}_fqdn": f"{n}.example.com" for n in ("opencloud", "collabora", "wopi")}
assert srv.required_vars("opencloud", {**OC, "var_ctid": "1"}) == OC and srv.required_vars("jellyfin", OC) == {}
lances.clear()
srv.threading.Thread, srv.EXEC_ENABLED = (lambda target, args, daemon: lances.append(args) or type("T", (), {"start": lambda self: None})()), True
DEMANDE_OC = {**DEMANDE, "source": "community", "id": "opencloud"}
for faux in ({}, {**OC, "var_opencloud_wopi_fqdn": " "}, {**OC, "var_opencloud_wopi_fqdn": "192.168.1.5"}, {**OC, "var_opencloud_wopi_fqdn": "a.fr\nb.fr"}):
    try:
        srv.r_store_install({**DEMANDE_OC, **faux}); raise AssertionError(f"accepté : {faux}")
    except srv.ApiError as e:
        assert e.status == 400, e.status
assert not lances
srv.r_store_install({**DEMANDE_OC, **OC})
assert lances[-1][-1] == OC, lances
srv.threading.Thread, srv.EXEC_ENABLED, srv.CATALOG_FILE = vrai_thread, exec_avant, catalogue_avant
# adresse fixe : proposée libre (ni machine éteinte, ni appareil qui répond, ni installation en cours), refusée si prise ou fausse
RESEAU = [{"iface": "vmbr0", "cidr": "192.168.1.10/24", "gateway": "192.168.1.1"}, {"iface": "vmbr1"}]
def faux_pve(m, path, params=None, timeout=30):
    return RESEAU if path.endswith("/network") else [{"node": "pve", "type": "lxc", "vmid": 9}] if path == "/cluster/resources" \
        else {"net0": "name=eth0,bridge=vmbr0,ip=192.168.1.201/24,gw=192.168.1.1"} if path.endswith("/config") else []
vrai_rep, srv.pve = srv.answering_ips, faux_pve
srv.answering_ips = lambda ips: {"192.168.1.1", "192.168.1.202"}
srv._store_jobs["t"] = {"status": "running", "ip": "192.168.1.203"}
assert srv.r_store_ip({"node": "pve", "bridge": "vmbr0"}) == {"ip": "192.168.1.204/24", "gateway": "192.168.1.1"}
assert srv.r_store_ip({"node": "pve", "bridge": "vmbr1"}) == {"ip": "", "gateway": ""}
for ip, gw, attendu in (("192.168.1.201/24", "192.168.1.1", 409), ("192.168.1.202/24", "192.168.1.1", 409), ("192.168.1.203/24", "192.168.1.1", 409),
                        ("192.168.1.204", "192.168.1.1", 400), ("192.168.1.255/24", "192.168.1.1", 400), ("192.168.1.204/24", "10.0.0.1", 400),
                        ("192.168.1.204/24", "", 400), ("192.168.1.204/24,hwaddr=x", "192.168.1.1", 400)):
    try:
        srv.chosen_ip({"ip": ip, "gateway": gw}); raise AssertionError(f"accepté : {ip} {gw}")
    except srv.ApiError as e:
        assert e.status == attendu, (ip, gw, e.msg)
assert srv.chosen_ip({}) is None and srv.chosen_ip({"ip": "192.168.1.204/24", "gateway": "192.168.1.1"}) == ("192.168.1.204/24", "192.168.1.1")
srv.answering_ips = lambda ips: set()   # même la box ne répond pas : le test ne prouve rien, on ne propose rien
assert srv.r_store_ip({"node": "pve", "bridge": "vmbr0"}) == {"ip": "", "gateway": "192.168.1.1"}
del srv._store_jobs["t"]
srv.answering_ips, srv.pve = vrai_rep, vrai_pve
for champs in srv.CS_REQUIRED.values():
    assert all(re.fullmatch(r"var_[a-z0-9_]+", f["name"]) and ("options" not in f or f.get("default", "") in ["", *f["options"]]) for f in champs), champs
PIEGE, job = "a'b\"; $(touch x) `id` é", {"log": []}
srv.install_community(job, "kometa", "zfs", "nas", "vmbr1", None, {"var_kometa_plex_token": PIEGE})
assert "touch x" not in " ".join(job["log"]) and "var_kometa_plex_token=…" in job["log"][0], job
recu = subprocess.run(["bash", "-c", "curl() { echo 'printf %s \"$var_kometa_plex_token\"'; }; export -f curl; " + cmds[-1]], capture_output=True, text=True)
assert recu.stdout == PIEGE, recu
srv.run_ssh_stream = vrai_ssh

# rapport du matin : une fois par jour à l'heure choisie ; un état partiel ne fait pas planter la surveillance
import datetime, tempfile
srv.DATA_DIR = tempfile.mkdtemp()
srv.AI_FILE, srv.APP_FILE = os.path.join(srv.DATA_DIR, "assistant.json"), os.path.join(srv.DATA_DIR, "app.json")
srv.APPS_SEEN_FILE = os.path.join(srv.DATA_DIR, "seen.json")
srv.EVENTS_FILE = os.path.join(srv.DATA_DIR, "events.json")
srv.ALERTS_FILE, srv.REPORTS_FILE = os.path.join(srv.DATA_DIR, "a.json"), os.path.join(srv.DATA_DIR, "r.json")
srv.write_json(srv.ALERTS_FILE, {"state": {"log": []}})
srv.pve = lambda m, path, params=None, timeout=30: []
started = []
srv.generate_report = lambda push=True: started.append(1)
srv.threading.Thread = lambda target, daemon: type("T", (), {"start": lambda self: target()})()
srv.r_alert_settings({"report": True, "report_time": "08:00"})
for hhmm, day, expect in (("07:59", 14, 0), ("08:00", 14, 1), ("21:00", 14, 1), ("08:05", 15, 2)):
    h, m = map(int, hhmm.split(":"))
    srv.local_now = lambda s=None, h=h, m=m, day=day: datetime.datetime(2026, 10, day, h, m)
    srv.monitor_once({"prev": {}, "first": False})
    assert len(started) == expect, (hhmm, day, started)
try:
    srv.r_alert_settings({"report_time": "25:00"})
    raise AssertionError("heure invalide acceptée")
except srv.ApiError:
    pass
# sécurité : sessions révocables, mot de passe changé dans l'app, journal des connexions
srv.AUTH_FILE = os.path.join(srv.DATA_DIR, "auth.json")
srv.APP_PASSWORD = "initial-pass"
srv.send_push = lambda *a: 0
srv.threading.Thread = lambda target, daemon, args=(): type("T", (), {"start": lambda self: target(*args)})()
assert srv.check_password("initial-pass") and not srv.check_password("initial-pas")
c1 = srv.make_session("100.64.0.1", "", "iPhone")
c2 = srv.make_session("100.64.0.2", "", "Mac")
sid1, sid2 = c1.split(".")[1], c2.split(".")[1]
assert srv.session_id(c1) == sid1 and srv.session_id(c2) == sid2
assert srv.session_id(c1[:-1] + ("1" if c1[-1] == "0" else "0")) is None and srv.session_id("123.abc") is None
srv.end_sessions(only=sid2)                                                    # déconnecter un seul appareil
assert srv.session_id(c2) is None and srv.session_id(c1) == sid1
c3 = srv.make_session()
srv.end_sessions(keep=sid1)                                                    # « déconnecter les autres appareils »
assert srv.session_id(c3) is None and srv.session_id(c1) == sid1
srv.end_sessions(keep=sid1, pw=srv.hash_pw("nouveau-mot-de-passe"))
assert srv.check_password("nouveau-mot-de-passe") and not srv.check_password("initial-pass") and srv.session_id(c1) == sid1
for i in range(35):
    srv.log_login(i % 2 == 0, "100.64.0.1", "", "Mozilla/5.0 (iPhone)")
st = srv.auth_state()
assert list(st["sessions"]) == [sid1] and st["warned"], st.keys()
ev = srv.r_events({"kind": "login"})["events"]
assert len(ev) == 35 and ev[0]["ok"] is True and ev[1]["title"] == "Mot de passe incorrect", ev[:2]   # plus récent d'abord
# store : suivi des apps installées, désinstallation (sauvegarde → arrêt → suppression), fusion dans l'onglet Apps
srv.threading.Thread = REAL_THREAD
srv.INSTALLED_FILE, srv.APPS_FILE = os.path.join(srv.DATA_DIR, "inst.json"), os.path.join(srv.DATA_DIR, "apps.json")
srv.APPS_SEEN_FILE = os.path.join(srv.DATA_DIR, "seen.json")
GUESTS = [{"vmid": 101, "node": "pve", "type": "lxc", "status": "running", "name": "hermes", "id": "lxc/101"}]
calls = []
def fake_pve(m, path, params=None, timeout=30):
    calls.append((m, path.split("?")[0]))
    if path == "/cluster/resources": return GUESTS
    if path.endswith("/storage"): return [{"storage": "local"}]
    return "UPID:x"
srv.pve, srv.wait_pve_task = fake_pve, lambda n, u: "OK"
job = {"name": "2FAuth", "source": "community", "log": []}
GUESTS.append({"vmid": 120, "node": "pve", "type": "lxc", "status": "running", "name": "2fauth", "id": "lxc/120"})
srv.remember_install(job, {101})                           # pas d'ID dans le journal : le seul nouveau conteneur
assert job["vmid"] == 120 and "120" in srv.read_json(srv.INSTALLED_FILE, {})
job["url"] = "http://192.0.2.9:8000"; srv.remember_install(job, {101})
srv._scan.update(at=srv.time.time(), data={"ips": {"lxc/120": "192.0.2.9"}, "ports": {}})
srv.is_up = lambda u: True
srv._up_cache.clear()
apps = srv.r_apps({})["apps"]
assert [(a["name"], a["store"]) for a in apps] == [("2FAuth", 120)], apps   # aucun port vu : lien gardé de l'installation
srv._scan["data"]["ports"] = {"lxc/120": {8000}}
apps = srv.r_apps({})["apps"]
assert [(a["name"], a["url"], a["store"]) for a in apps] == [("2FAuth", "http://192.0.2.9:8000", 120)], apps
# masquée avant la mise à jour (id par port) puis ré-affichée : le réglage est déplacé, et « afficher » l'emporte
cfg = srv.load_apps_cfg(); cfg["over"] = {"lxc/120:8000": {"hidden": True}}; srv.save_apps_cfg(cfg)
assert srv.r_apps({})["apps"][0].get("hidden") is True
srv.r_apps_save({"op": "edit", "id": apps[0]["id"], "hidden": False})
assert not srv.r_apps({})["apps"][0].get("hidden") and "lxc/120:8000" not in srv.load_apps_cfg()["over"]
assert srv.r_apps({})["apps"][0]["added"] is True                 # app du Store : sur l'écran d'office
srv.r_apps_save({"op": "edit", "id": apps[0]["id"], "added": False})
assert srv.r_apps({})["apps"][0]["added"] is False                # retirée : reste en suggestion
srv.r_apps_save({"op": "edit", "id": apps[0]["id"], "added": True})
mine = srv.r_apps({"mine": 1})["apps"]                            # rapide : depuis la mémoire, sans fouiller les machines
assert [(m["name"], m["url"], m["added"]) for m in mine] == [("2FAuth", "http://192.0.2.9:8000", True)], mine
srv.r_apps_save({"op": "edit", "id": apps[0]["id"], "icon": "Vaultwarden"})
assert srv.r_apps({})["apps"][0]["icon"] == "vaultwarden"
for bad in ("javascript:alert(1)", "http://x/a.png", "a b"):
    try:
        srv.r_apps_save({"op": "edit", "id": apps[0]["id"], "icon": bad}); raise AssertionError(bad)
    except srv.ApiError:
        pass
try:
    srv.r_store_uninstall({"vmid": 101}); raise AssertionError("machine hors Store désinstallable")
except srv.ApiError:
    pass
calls.clear(); srv.uninstall({"name": "2FAuth", "log": []}, 120, True)
srv.run_store_job({"name": "Demo", "source": "x", "log": []}, "uninstall", 999, False)   # machine absente : échec journalisé
assert srv.r_events({"kind": "store"})["events"][0]["title"] == "Demo : échec"
assert [c for c in calls if c[0] != "GET"] == [("POST", "/nodes/pve/vzdump"), ("POST", "/nodes/pve/lxc/120/status/stop"),
                                              ("DELETE", "/nodes/pve/lxc/120")], calls
assert srv.read_json(srv.INSTALLED_FILE, {}) == {}
srv.wait_pve_task = lambda n, u: "backup failed"; calls.clear()
try:
    srv.uninstall({"name": "x", "log": []}, 120, True); raise AssertionError
except srv.ApiError as e:
    assert "rien n'a été supprimé" in e.msg and not any(c[0] == "DELETE" for c in calls)
# installation ratée : cause expliquée, conteneur laissé repéré, suppression ou nouvel essai avec les mêmes réglages
monde = {"g": {101: "mac=A"}, "suppr": [], "echec": True, "etats": []}
def pve3(m, path, params=None, timeout=30):
    vmid = next((int(x) for x in path.split("?")[0].split("/") if x.isdigit()), None)
    if path == "/cluster/resources": return [{"vmid": v, "node": "pve", "type": "lxc", "status": "running", "name": f"ct{v}"} for v in monde["g"]]
    if path.endswith("/config"): return {"net0": monde["g"][vmid]}
    if m == "DELETE": monde["suppr"].append(vmid); monde["g"].pop(vmid)
    return "UPID:x"
def faux_script(cmd, cb, timeout):
    monde["cmd"] = cmd
    monde["g"][104] = f"mac=B{len(monde['suppr'])}"
    cb("Container ID: 104")
    if monde["echec"]: cb("Installation failed in container 104 (exit code: 64)")
    return 1 if monde["echec"] else 0
garde = (srv.pve, srv.wait_pve_task, srv.run_ssh_stream, srv.run_ssh, srv.threading.Thread, srv.EXEC_ENABLED, srv.CATALOG_FILE)
srv.pve, srv.wait_pve_task, srv.run_ssh_stream, srv.run_ssh = pve3, lambda n, u: "OK", faux_script, lambda *a, **k: (0, "")
srv.threading.Thread = lambda target, args, daemon: type("T", (), {"start": lambda self: target(*args)})()   # tout de suite
srv.EXEC_ENABLED, srv.CATALOG_FILE = True, os.path.join(srv.DATA_DIR, "cat3.json")
srv._store_requests.clear(); srv._store_jobs.clear()
srv.write_json(srv.CATALOG_FILE, {"at": int(srv.time.time()), "items": [{"id": "kometa", "name": "Kometa", "cpu": 2, "ram": 2048, "disk": 8}]})
KO = {**DEMANDE, "source": "community", "id": "kometa", "var_kometa_tmdb_key": "SECRET1", "var_kometa_plex_url": "http://x", "var_kometa_plex_token": "SECRET2",
      "cpu": "2", "ram": "4096", "disk": ""}
def rate(**kw): return srv.r_store_job({"id": srv.r_store_install({**KO, **kw})["job"]})
j = rate()
assert j["status"] == "error" and j["leftover"] == 104 and j["retry"] and "réglage" in j["error"] and "(code 64)" in j["error"], j
assert "SECRET" not in srv.json.dumps(j), j                               # lisible par l'app : aucun jeton
assert "var_ram=4096" in monde["cmd"] and "var_cpu" not in monde["cmd"] and "var_disk" not in monde["cmd"], monde["cmd"]
k = srv.r_store_job({"id": srv.r_store_failed({"id": j["id"], "op": "cleanup"})["job"]})
assert k["status"] == "done" and monde["suppr"] == [104] and 101 in monde["g"] and not j["leftover"], (k, monde)
def refuse(code, **d):
    try: srv.r_store_failed(d); raise AssertionError(f"accepté : {d}")
    except srv.ApiError as e: assert e.status == code, (d, e.msg)
refuse(404, id=j["id"], op="cleanup"); refuse(409, id=j["id"], op="retry"); refuse(404, id="zz", op="retry"); refuse(400, id=j["id"], op="rm")
j = rate(); monde["echec"] = False                                       # nouvel essai : supprime, réinstalle avec les mêmes valeurs
r = srv.r_store_job({"id": srv.r_store_failed({"id": j["id"], "op": "retry"})["job"]})
assert r["status"] == "done" and monde["suppr"] == [104, 104] and "SECRET2" in monde["cmd"] and "var_ram=4096" in monde["cmd"], (r, monde)
assert not srv._store_requests, srv._store_requests                      # réussi ou nettoyé : plus aucun jeton en mémoire
monde["g"].pop(104); monde["echec"] = True; j = rate()
monde["g"][104] = "mac=AUTRE"                                            # l'ID 104 a été repris par une autre machine : on n'y touche pas
r = srv.r_store_job({"id": srv.r_store_failed({"id": j["id"], "op": "retry"})["job"]})
assert r["status"] == "error" and "rien n'a été supprimé" in r["error"] and 104 in monde["g"] and monde["suppr"] == [104, 104], (r, monde)
before = {101, 104}
assert srv.find_leftover({"vmid": 101}, before) is None                  # existait avant : jamais considéré comme un reste
for mauvais in ({"ram": "abc"}, {"cpu": "0"}, {"disk": "-5"}, {"ram": "1e9"}):
    try: srv.chosen_size(mauvais, {}); raise AssertionError(mauvais)
    except srv.ApiError: pass
assert "disque" in srv.explain_failure(1, ["E: write error: No space left on device"]) and "(code 1)" in srv.explain_failure(1, [])
assert all(msg and (pat or codes) for pat, codes, msg in srv.FAILURES)
srv.pve, srv.wait_pve_task, srv.run_ssh_stream, srv.run_ssh, srv.threading.Thread, srv.EXEC_ENABLED, srv.CATALOG_FILE = garde
srv._store_requests.clear()
# conversations Hermes : enregistrement, liste (plus récente d'abord), suppression, validation
srv.CHATS_FILE = os.path.join(srv.DATA_DIR, "chats.json")
srv.r_chat_save({"id": "aaaa1111", "title": "  Disque   plein ?  ", "messages": [{"role": "user", "content": "x"}, {"role": "system", "content": "pirate"}]})
srv.r_chat_save({"id": "bbbb2222", "messages": [{"role": "assistant", "content": "☀️ Rapport"}], "report": "r1"})
c = srv.r_chat_get({"id": "aaaa1111"})
assert c["title"] == "Disque plein ?" and [m["role"] for m in c["messages"]] == ["user"], c        # rôle inconnu écarté
lst = srv.r_chats({})["chats"]
assert {x["id"] for x in lst} == {"aaaa1111", "bbbb2222"} and next(x for x in lst if x["id"] == "bbbb2222")["report"] == "r1"
for bad in ({"id": "../etc", "messages": []}, {"id": "aaaa1111", "messages": "x"}):
    try:
        srv.r_chat_save(bad); raise AssertionError(bad)
    except srv.ApiError:
        pass
srv.r_chat_delete({"id": "aaaa1111"})
assert [x["id"] for x in srv.r_chats({})["chats"]] == ["bbbb2222"]
# assistant : Hermes de .env repris une seule fois, clé jamais renvoyée, fichier 0600, interrupteur (ancien nom « hermes » compris)
os.remove(srv.AI_FILE) if os.path.exists(srv.AI_FILE) else None
srv.HERMES_URL, srv.HERMES_KEY = "http://h:8642", "hermes-cle-secrete-1234"
st = srv.ai_state()
assert [p["type"] for p in st["providers"]] == ["hermes"] and st["default"] == st["report"] == {"provider": "hermes", "model": ""}
assert os.stat(srv.AI_FILE).st_mode & 0o777 == 0o600
pub = srv.r_assistant({})
assert "hermes-cle-secrete" not in str(pub) and pub["providers"][0]["key"] == "••••1234", pub
assert srv.hermes_on() and srv.r_app_settings({"hermes": False})["hermes"] is False and not srv.hermes_on()
assert srv.r_app_settings({"hermes": True})["hermes"] and srv.hermes_on()
srv.HERMES_URL = ""
assert len(srv.ai_state()["providers"]) == 1                       # reprise faite une fois pour toutes
# fournisseurs : préréglage, clé gardée si vide, adresse changée = clé à retaper, entrées vérifiées
ds = srv.r_assistant_provider({"preset": "deepseek", "key": "sk-deepseek-0000-abcd"})["id"]
P = srv.ai_provider(srv.ai_state(), ds)
assert (P["type"], P["url"], P["key"], P["name"]) == ("openai", "https://api.deepseek.com", "sk-deepseek-0000-abcd", "DeepSeek"), P
srv.r_assistant_provider({"id": ds, "preset": "deepseek", "name": "DS"})
assert srv.ai_provider(srv.ai_state(), ds)["key"] == "sk-deepseek-0000-abcd" and srv.ai_provider(srv.ai_state(), ds)["name"] == "DS"
for bad in ({"id": ds, "preset": "deepseek", "url": "https://evil.example/v1"}, {"preset": "nope"}, {"preset": "custom", "url": "ftp://x"},
            {"preset": "custom"}, {"preset": "openai", "key": "a b"}, {"id": "absent", "preset": "openai"}):
    try:
        srv.r_assistant_provider(bad); raise AssertionError(bad)
    except srv.ApiError:
        pass
srv.r_assistant_provider({"id": ds, "preset": "deepseek", "url": "https://other.example/v1", "key": "sk-nouvelle-cle-5678"})
assert srv.ai_provider(srv.ai_state(), ds)["url"] == "https://other.example/v1"
srv.r_assistant_settings({"default": {"provider": ds, "model": "deepseek-chat"}, "report": None})
assert srv.ai_state()["default"] == {"provider": ds, "model": "deepseek-chat"} and srv.ai_state()["report"] is None
try:
    srv.r_assistant_settings({"default": {"provider": "zzz", "model": "x"}}); raise AssertionError("fournisseur inconnu accepté")
except srv.ApiError:
    pass
srv.r_assistant_delete({"id": ds})
assert srv.ai_state()["default"] == {"provider": "hermes", "model": ""} and not srv.ai_provider(srv.ai_state(), ds)
# même ID réutilisé par Proxmox pour une autre machine : jamais désinstallée par erreur
assert srv.same_guest({"guest": "2fauth"}, {"name": "2fauth"}) and not srv.same_guest({"guest": "2fauth"}, {"name": "nas"})
assert srv.same_guest({}, {"name": "x"}) and not srv.same_guest({"guest": "x"}, None)
# heure locale (le conteneur est en UTC)
assert srv.local_time(0, {"tz": "Europe/Paris"}).hour == 1 or not srv.local_time(0, {"tz": "Europe/Paris"}).tzinfo
# app hors ligne : seulement après 2 échecs de suite, et seulement si l'app a déjà répondu
st = {}
A = lambda up, i="lxc/101:8096", h=False: [{"id": i, "name": "Jellyfin", "url": "http://x:8096", "up": up, "hidden": h, "added": True}]
assert srv.check_apps(st, A(True)) == ([], [])
assert srv.check_apps(st, A(False))[0] == []                      # un raté isolé : rien
assert len(srv.check_apps(st, A(False))[0]) == 1                  # deux ratés : alerte
assert srv.check_apps(st, A(False))[0] == []                      # pas de répétition
assert srv.check_apps(st, A(True)) == ([], ["Jellyfin"])          # revenue
st2 = {}
for _ in range(3):
    assert srv.check_apps(st2, A(False, "link:dead"))[0] == []     # jamais vue en ligne : pas d'alerte
assert srv.check_apps(st, A(False, h=True)) == ([], []) and st == {}   # masquée : oubliée
# mises à jour : conteneur (texte), VM (JSON de l'agent QEMU), VM sans agent, hôte
import json as _j
OUT = "\n".join(["@@host", "pm=apt", "bash", "@@101", "pm=apk", "musl", "busybox",
                  "@@104", _j.dumps({"exitcode": 0, "exited": 1, "out-data": "pm=apt\nopenssl\n"}), "@@105"])
f = srv.parse_updates(OUT)
assert f["host"] == {"pm": "apt", "packages": ["bash"]} and f[101] == {"pm": "apk", "packages": ["musl", "busybox"]}
assert f[104] == {"pm": "apt", "packages": ["openssl"]} and f[105] == {"pm": None, "packages": []}, f
assert srv.qm_output(_j.dumps({"pid": 42}))[0] == 124            # délai dépassé : pas un succès
assert srv.qm_output(_j.dumps({"exitcode": 3, "exited": 1, "err-data": "E"})) == (3, "E")
assert "qm guest exec 104 --timeout 60" in srv.guest_exec({"type": "qemu", "vmid": 104}, "id", 60)
# réglages d'une machine : démarrage avec le serveur, ressources, agrandissement du disque
put = []
def fake(m, path, params=None, timeout=30):
    put.append((m, path, params))
    if path.endswith("/config") and m == "GET": return {"scsi0": "local-lvm:vm-104-disk-0,size=32G"}
    if path.endswith("/status/current"): return {"status": "running"}
    return "UPID:x"
srv.pve, srv.wait_pve_task = fake, lambda n, u: "OK"
assert srv.r_guest_config({"node": "pve", "type": "lxc", "vmid": 101, "onboot": True})["onboot"] == 1
assert put[0] == ("PUT", "/nodes/pve/lxc/101/config", {"onboot": 1})
put.clear(); r = srv.r_guest_config({"node": "pve", "type": "qemu", "vmid": 104, "cores": 4, "memory": 4096, "disk_grow": 8})
assert ("PUT", "/nodes/pve/qemu/104/config", {"cores": 4, "memory": 4096}) in put
assert ("PUT", "/nodes/pve/qemu/104/resize", {"disk": "scsi0", "size": "+8G"}) in put and r["restart_needed"] is True
for bad in ({"cores": 0}, {"memory": "x"}, {"disk_grow": 99999}, {}):
    try:
        srv.r_guest_config({"node": "pve", "type": "lxc", "vmid": 101, **bad}); raise AssertionError(bad)
    except srv.ApiError:
        pass
# santé des disques : température SATA / NVMe, problèmes, alerte une fois par jour
assert srv.parse_smart_temp({"attributes": [{"id": 194, "name": "Temperature_Celsius", "raw": "38 (Min/Max 20/45)"}]}) == 38
assert srv.parse_smart_temp({"type": "text", "text": "Critical Warning: 0x00\nTemperature:                        41 Celsius\n"}) == 41
assert srv.parse_smart_temp({}) is None
D = lambda **k: {"node": "pve", "dev": "/dev/sda", "model": "WD Red", "type": "hdd", "health": "PASSED", "wearout": None, "temp": 40, **k}
assert srv.disk_problems(D()) == [] and srv.disk_problems(D(health="UNKNOWN")) == []
assert len(srv.disk_problems(D(health="FAILED", temp=58))) == 2           # HDD : 55 °C max
assert srv.disk_problems(D(type="nvme", temp=58)) == [] and srv.disk_problems(D(type="ssd", wearout=92))
al = {}
assert len(srv.check_disks([D(health="FAILED")], al, NOW)) == 1
assert srv.check_disks([D(health="FAILED")], al, NOW + 3600) == []         # pas de répétition dans la journée
assert srv.check_disks([D()], al, NOW + 7200) == [] and al == {}           # réparé : réarmé
# horaires : à l'heure dite (10 min de marge), une seule fois par jour, selon les jours choisis
import datetime as _dt
IT = [{"id": "a", "time": "23:00", "days": "week", "enabled": True}, {"id": "b", "time": "08:00", "days": "weekend", "enabled": True},
      {"id": "c", "time": "23:00", "days": "all", "enabled": False}]
done = {}
wed = lambda h, m: _dt.datetime(2026, 10, 14, h, m)        # mercredi
assert srv.due_schedules(IT, wed(22, 59), done) == []
assert [i["id"] for i in srv.due_schedules(IT, wed(23, 3), done)] == ["a"]
assert srv.due_schedules(IT, wed(23, 4), done) == []                    # déjà fait aujourd'hui
assert srv.due_schedules(IT, _dt.datetime(2026, 10, 15, 23, 15), done) == []   # plus de 10 min de retard
assert [i["id"] for i in srv.due_schedules(IT, _dt.datetime(2026, 10, 17, 8, 0), {})] == ["b"]   # samedi
srv.SCHED_FILE = os.path.join(srv.DATA_DIR, "sched.json")
r = srv.r_schedules_save({"op": "add", "node": "pve", "type": "qemu", "vmid": 104, "action": "shutdown", "time": "23:30", "days": "all"})
sid = r["items"][0]["id"]
assert srv.r_schedules_save({"op": "toggle", "id": sid})["items"][0]["enabled"] is False
for bad in ({"action": "reboot"}, {"time": "25:00"}, {"days": "lundi"}):
    try:
        srv.r_schedules_save({"op": "add", "node": "pve", "type": "lxc", "vmid": 101, "action": "start", "time": "07:00", "days": "all", **bad}); raise AssertionError(bad)
    except srv.ApiError:
        pass
assert srv.r_schedules_save({"op": "delete", "id": sid})["items"] == []
calls = []
srv.pve = lambda m, path, params=None, timeout=30: calls.append((m, path))
G2 = [{"vmid": 104, "type": "qemu", "node": "pve", "status": "stopped", "name": "jeux"}]
srv.run_schedule({"vmid": 104, "type": "qemu", "action": "start", "time": "08:00"}, G2)
srv.run_schedule({"vmid": 104, "type": "qemu", "action": "shutdown", "time": "23:00"}, G2)   # déjà éteinte : rien
assert calls == [("POST", "/nodes/pve/qemu/104/status/start")], calls
assert srv.r_events({})["events"][0]["title"] == "Allumage programmé : VM 104 « jeux »"
# horaire sur plusieurs machines : ordre respecté, machines déjà éteintes ignorées, une ligne de Journal
calls.clear()
G3 = [{"vmid": v, "type": "lxc", "node": "pve", "status": st, "name": f"c{v}"} for v, st in ((106, "running"), (107, "stopped"), (108, "running"))]
srv.run_schedule({"action": "shutdown", "time": "21:00", "targets": [{"node": "pve", "type": "lxc", "vmid": v} for v in (106, 107, 108)]}, G3)
assert calls == [("POST", "/nodes/pve/lxc/106/status/shutdown"), ("POST", "/nodes/pve/lxc/108/status/shutdown")], calls
assert srv.r_events({})["events"][0]["title"] == "Extinction programmée : 2 machines".replace("programmée", "programmé")
srv.write_json(srv.SCHED_FILE, [{"id": "old", "node": "pve", "type": "qemu", "vmid": 104, "action": "start", "time": "08:00", "days": "all", "enabled": True}])
assert srv.load_sched()[0]["targets"] == [{"node": "pve", "type": "qemu", "vmid": 104}]    # ancien format repris
r = srv.r_schedules_save({"op": "add", "action": "shutdown", "time": "21:00", "days": "all",
                          "targets": [{"node": "pve", "type": "lxc", "vmid": 106}, {"node": "pve", "type": "lxc", "vmid": 107}, {"node": "pve", "type": "lxc", "vmid": 106}]})
new = r["items"][-1]; assert len(new["targets"]) == 2                                  # doublon retiré
r = srv.r_schedules_save({"op": "update", "id": new["id"], "action": "shutdown", "time": "22:00", "days": "week", "targets": new["targets"]})
assert r["items"][-1]["time"] == "22:00" and r["items"][-1]["enabled"] is True
r = srv.r_schedules_save({"op": "remove_target", "id": new["id"], "type": "lxc", "vmid": 106}); assert len(r["items"][-1]["targets"]) == 1
r = srv.r_schedules_save({"op": "remove_target", "id": new["id"], "type": "lxc", "vmid": 107}); assert all(i["id"] != new["id"] for i in r["items"])
try:
    srv.r_schedules_save({"op": "add", "action": "start", "time": "08:00", "days": "all", "targets": []}); raise AssertionError
except srv.ApiError:
    pass
# désinstaller avec sauvegarde, puis réinstaller : même ID si libre, sinon un nouveau ; retour dans l'onglet Apps
srv.REMOVED_FILE = os.path.join(srv.DATA_DIR, "removed.json")
world = {"guests": [{"vmid": 130, "node": "pve", "type": "lxc", "status": "running", "name": "kuma", "id": "lxc/130"}], "calls": []}
BK = {"volid": "local:backup/vzdump-lxc-130-2026_10_14.tar.zst", "ctime": NOW, "vmid": 130}
def fake2(m, path, params=None, timeout=30):
    world["calls"].append((m, path.split("?")[0], params))
    if path == "/cluster/resources": return world["guests"]
    if path == "/cluster/nextid": return "140"
    if path.endswith("/config"): return {"rootfs": "local-lvm:vm-130-disk-0,size=4G"}
    if path.endswith("/storage"): return [{"storage": "local", "content": "backup,vztmpl"}]
    if path.endswith("/content"): return [BK]
    if m == "DELETE": world["guests"] = [g for g in world["guests"] if g["vmid"] != 130]
    if m == "POST" and path == "/nodes/pve/lxc": world["guests"].append({"vmid": params["vmid"], "node": "pve", "type": "lxc", "status": "stopped", "name": "kuma", "id": f"lxc/{params['vmid']}"})
    return "UPID:x"
srv.pve, srv.wait_pve_task = fake2, lambda n, u: "OK"
srv.write_json(srv.INSTALLED_FILE, {"130": {"name": "Uptime Kuma", "source": "community", "url": "http://x:3001", "guest": "kuma"}})
srv.uninstall({"name": "Uptime Kuma", "log": []}, 130, True)
rem = srv.r_store_removed({})["items"]
assert len(rem) == 1 and rem[0]["volid"] == BK["volid"] and rem[0]["storage"] == "local-lvm"
job = {"name": "Uptime Kuma", "source": "community", "log": []}
srv.restore_app(job, rem[0]["id"])
create = [c for c in world["calls"] if c[0] == "POST" and c[1] == "/nodes/pve/lxc"][-1][2]
assert create == {"vmid": 130, "ostemplate": BK["volid"], "restore": 1, "storage": "local-lvm"}, create   # ID d'origine libre
assert "130" in srv.read_json(srv.INSTALLED_FILE, {}) and srv.r_store_removed({})["items"] == []
# réponses de Hermes suivies par le serveur : enregistrées dans la conversation, notification si l'app est fermée
import io, contextlib
pushes = []
srv.send_push = lambda *a: pushes.append(a) or 1
srv.write_json(srv.CHATS_FILE, {"cafe0001": {"id": "cafe0001", "title": "t", "updated": 0, "messages": [
    {"role": "user", "content": "Redémarre jellyfin"}, {"role": "assistant", "content": "", "typing": True, "runId": "run_x"}]}})
def stream(*evs):
    body = "".join(f"data: {_j.dumps(e)}\n\n" for e in evs).encode()
    return contextlib.closing(io.BytesIO(body)) if False else io.BytesIO(body)
HP = srv.ai_provider(srv.ai_state(), "hermes")
srv.new_run("run_x", "cafe0001", HP)
srv.pump_run("run_x", stream({"event": "tool.started", "tool": "terminal"}, {"event": "approval.request", "command": "pct reboot 103"},
                             {"event": "approval.responded", "choice": "once"}, {"event": "message.delta", "delta": "C'est "},
                             {"event": "run.completed", "output": "C'est fait **jellyfin** redémarré"}))
m = srv.r_chat_get({"id": "cafe0001"})["messages"][1]
assert m["content"] == "C'est fait **jellyfin** redémarré" and m["typing"] is False and m["tools"] == ["terminal"], m
assert m["approvals"][0]["answer"] == "once" and srv._runs["run_x"]["done"]
assert [p[0] for p in pushes] == ["🛡️ Hermes attend ton autorisation", "💬 Hermes a répondu"] and pushes[1][2] == "/#chat=cafe0001", pushes
assert pushes[1][1] == "C'est fait jellyfin redémarré"
# quelqu'un regarde : pas de notification ; Hermes coupe sans fin : réponse close proprement
pushes.clear()
srv.new_run("run_y", None, HP)
srv._runs["run_y"]["listeners"] = 1
srv.pump_run("run_y", stream({"event": "message.delta", "delta": "début"}))
assert pushes == [] and srv._runs["run_y"]["events"][-1]["event"] == "run.interrupted"
# un appareil en retard ne remplace pas une réponse terminée par sa version « en cours »
srv.r_chat_save({"id": "cafe0001", "messages": [{"role": "user", "content": "Redémarre jellyfin"},
                                                {"role": "assistant", "content": "", "typing": True, "runId": "run_x"}]})
m = srv.r_chat_get({"id": "cafe0001"})["messages"][1]
assert m["typing"] is False and m["content"].startswith("C'est fait"), m
# sauvegardes planifiées : calendrier Proxmox, garde, machines ; repli SSH (pvesh) si le jeton n'a pas le droit
assert srv.bk_schedule({"time": "01:30", "days": "all"}) == "01:30" and srv.bk_schedule({"time": "21:00", "days": "week"}) == "mon..fri 21:00"
assert srv.bk_schedule({"raw": "sat 02:00"}) == "sat 02:00"
for bad in ({"time": "25:00", "days": "all"}, {"raw": "$(reboot)"}):
    try:
        srv.bk_schedule(bad); raise AssertionError(bad)
    except srv.ApiError:
        pass
P = srv.backup_job_params({"time": "02:00", "days": "sun", "storage": "local", "vmids": [103, "101", "x"], "keep": 7})
assert P["schedule"] == "sun 02:00" and P["vmid"] == "101,103" and P["prune-backups"] == "keep-last=7" and "all" not in P
assert srv.backup_job_params({"time": "02:00", "days": "all", "storage": "local", "all": True, "keep": 3})["all"] == 1
assert srv.keep_last("keep-daily=3,keep-last=5") == 5 and srv.keep_last(None) is None
ssh = []
def deny(m, path, params=None, timeout=30):
    if m != "GET": raise srv.ApiError(403, "Proxmox : Permission check failed (/, Sys.Modify)")
    return []
srv.pve, srv.EXEC_ENABLED = deny, True
srv.run_ssh = lambda cmd, timeout=60: ssh.append(cmd) or (0, "")
srv.r_backup_job({"op": "add", "time": "01:00", "days": "all", "storage": "local", "all": True, "keep": 7})
assert ssh[-1].startswith("pvesh create /cluster/backup ") and "--schedule 01:00" in ssh[-1] and "--prune-backups keep-last=7" in ssh[-1], ssh
srv.r_backup_job({"op": "delete", "id": "backup-1a2b"})
assert ssh[-1].startswith("pvesh delete /cluster/backup/backup-1a2b"), ssh
print("ok")

# autorisation lxc-approve : seule une ligne « mot ID [-- commande simple] » est écrite sur l'hôte
srv.EXEC_ENABLED, sent = True, []
srv.run_ssh = lambda c, timeout=60: (sent.append(c), (0, ""))[1]
srv.r_lxc_approve({"grant": "exec 110 -- bash -s"})
assert sent[-1] == "printf 'approve %s %s\\n' \"$(date +%s)\" 'exec 110 -- bash -s' > /root/.lxc-approve", sent[-1]
for bad in ("exec 110 -- bash; rm -rf /", "exec abc", "exec 110 -- $(id)", "exec 110\nx"):
    try:
        srv.r_lxc_approve({"grant": bad}); raise AssertionError(bad)
    except srv.ApiError:
        pass

# téléchargements qBittorrent : noms lisibles, nouveaux et terminés
for raw, nice in (("[YTS] Dune.Part.Two.2024.1080p.WEB-DL.x264", "Dune Part Two (2024)"), ("The.Bear.S03E02.MULTI.1080p", "The Bear S03E02"),
                  ("Shogun.S01.COMPLETE.1080p", "Shogun S01"), ("Interstellar 2014 2160p", "Interstellar (2014)"), ("Big_Buck_Bunny.mkv", "Big Buck Bunny")):
    assert srv.pretty_name(raw) == nice, (raw, srv.pretty_name(raw))
known = {}
assert [t for t, _, _ in srv.check_downloads(known, [{"hash": "a", "name": "A.2020", "progress": 0.1}])] == ["⬇️ Téléchargement lancé"]
assert srv.check_downloads(known, [{"hash": "a", "name": "A.2020", "progress": 0.5}]) == []
assert [t for t, _, _ in srv.check_downloads(known, [{"hash": "a", "name": "A.2020", "progress": 1}])] == ["✅ Téléchargement terminé"]
assert srv.check_downloads(known, [{"hash": "a", "progress": 1}]) == [] and srv.check_downloads(known, []) == [] and known == {}
assert "qb_pass" not in srv.public_settings({"qb_pass": "x"}) and srv.public_settings({"qb_pass": "x"})["qb_pass_set"]

# ---------------------------------------------------------------- assistant direct : faux fournisseurs locaux (sans clé ni frais)
import http.server, threading
A = srv.assistant
m = A.mask('DB_PASSWORD=hunter2\n"api_key": "abc"\nAuthorization: Bearer xyz.123\nport=8080\n'
           '-----BEGIN OPENSSH PRIVATE KEY-----\nAAA\n-----END OPENSSH PRIVATE KEY-----')
assert not any(x in m for x in ("hunter2", "abc", "xyz", "AAA")) and "port=8080" in m and "DB_PASSWORD=•••" in m, m
assert A.clip("x" * 9000).startswith("(…début coupé…)") and len(A.clip("x" * 9000)) < 8100 and A.clip("ok") == "ok"
for bad in ({"target": "lxc", "command": "ls"}, {"target": "root", "command": "ls"}, {"target": "host", "command": " "}, None,
            {"target": "qemu", "vmid": "101", "command": "ls"}, {"target": "host", "command": "x" * 5000}):
    assert A.check_args(bad), bad
assert A.check_args({"target": "lxc", "vmid": 101, "command": "ls", "reason": "r"}) is None
assert "Limite" in A.tool_result({"target": "host", "command": "ls"}, {"n": A.MAX_CMDS}, lambda a: "once", lambda a: (0, ""))


class FakeAI(http.server.BaseHTTPRequestHandler):
    """Rejoue FakeAI.script (une réponse par requête POST) ; garde chaque requête dans FakeAI.calls."""
    script, calls = [], []

    def log_message(self, *a):
        pass

    def reply(self, ctype, body):
        self.send_response(200)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        self.reply("application/json", _j.dumps({"data": [{"id": "m-b", "type": "model"}, {"id": "m-a", "type": "model"}],
                                                 "has_more": False, "first_id": "m-b", "last_id": "m-a"}).encode())

    def do_POST(self):
        req = _j.loads(self.rfile.read(int(self.headers["Content-Length"])))
        FakeAI.calls.append({"path": self.path, "auth": self.headers.get("Authorization") or self.headers.get("x-api-key"),
                             "beta": self.headers.get("anthropic-beta"), "body": req})
        out = FakeAI.script.pop(0)
        self.reply("text/event-stream" if req.get("stream") else "application/json", out.encode())


fake = http.server.ThreadingHTTPServer(("127.0.0.1", 0), FakeAI)
threading.Thread(target=fake.serve_forever, daemon=True).start()
BASE_URL = f"http://127.0.0.1:{fake.server_address[1]}"


def oai(*chunks):  # flux au format OpenAI
    return "".join(f"data: {_j.dumps({'choices': [{'index': 0, 'delta': c}]})}\n\n" for c in chunks) + "data: [DONE]\n\n"


def call(cmd, vmid=101, idx=0, cid="call_1"):
    args = _j.dumps({"target": "lxc", "vmid": vmid, "command": cmd, "reason": "voir le disque"})
    return {"tool_calls": [{"index": idx, "id": cid, "type": "function", "function": {"name": "run_command", "arguments": args[:15]}}]}, \
           {"tool_calls": [{"index": idx, "function": {"arguments": args[15:]}}]}


def answer(run_id, choice):
    """Attend la demande d'autorisation puis répond comme l'app."""
    for _ in range(200):
        req = [e for e in srv._runs[run_id]["events"] if e.get("event") == "approval.request"]
        if len(req) > len([e for e in srv._runs[run_id]["events"] if e.get("event") == "approval.responded"]):
            return srv.r_approval({"run_id": run_id, "choice": choice, "request_id": req[-1]["request_id"]})
        srv.time.sleep(0.02)
    raise AssertionError("pas de demande d'autorisation")


ran, pushes[:] = [], []
srv.exec_command = lambda typ, vmid, cmd: ran.append((typ, vmid, cmd)) or (0, "/dev/sda1 80%\nTOKEN=abc123")
srv.EXEC_ENABLED = True
OP = srv.r_assistant_provider({"preset": "custom", "name": "Mistral", "url": BASE_URL + "/v1", "key": "sk-mistral-test-0001"})["id"]
assert srv.r_assistant_models({"id": OP})["models"] == ["m-a", "m-b"]
srv.write_json(srv.CHATS_FILE, {"beef0001": {"id": "beef0001", "title": "t", "updated": 0, "messages": [
    {"role": "user", "content": "Mon disque ?"}, {"role": "assistant", "content": "", "typing": True, "runId": "pvh_1"}]}})

# enquête au format OpenAI : texte -> commande -> accord -> sortie (secrets masqués) renvoyée -> réponse finale
FakeAI.script[:] = [oai({"content": "Je regarde."}, *call("df -h")), oai({"content": "Le disque est à 80 %."})]
srv.new_run("pvh_1", "beef0001", srv.ai_provider(srv.ai_state(), OP), local=True)
t = threading.Thread(target=srv.agent_run, args=("pvh_1", "m-a", "SYS", [{"role": "user", "content": "Mon disque ?"}]))
t.start(); answer("pvh_1", "once"); t.join(5)
evs = srv._runs["pvh_1"]["events"]
assert [e["event"] for e in evs if e["event"] != "message.delta"] == ["approval.request", "approval.responded", "tool.started", "run.completed"], evs
ap = next(e for e in evs if e["event"] == "approval.request")
assert ap["command"] == "df -h" and ap["description"] == "CT 101 — voir le disque" and ap["choices"] == ["once", "session", "deny"], ap
assert ran == [("lxc", 101, "df -h")] and srv._runs["pvh_1"]["done"]
c1, c2 = FakeAI.calls[-2:]
assert c1["path"] == "/v1/chat/completions" and c1["auth"] == "Bearer sk-mistral-test-0001" and c1["body"]["model"] == "m-a"
assert c1["body"]["messages"][0] == {"role": "system", "content": "SYS"} and c1["body"]["tools"][0]["function"]["name"] == "run_command"
tool_msg = c2["body"]["messages"][-1]
assert tool_msg["role"] == "tool" and tool_msg["tool_call_id"] == "call_1" and "TOKEN=•••" in tool_msg["content"] and "abc123" not in tool_msg["content"], tool_msg
assert c2["body"]["messages"][-2]["tool_calls"][0]["function"]["arguments"].endswith('"voir le disque"}')
msg = srv.r_chat_get({"id": "beef0001"})["messages"][1]
assert msg["content"] == "Je regarde.\n\nLe disque est à 80 %." and msg["tools"] == ["CT 101 · df -h → 0"] and msg["typing"] is False, msg
assert [p[0] for p in pushes] == ["🛡️ Mistral attend ton autorisation", "💬 Mistral a répondu"], pushes
assert srv.read_json(srv.EVENTS_FILE, [])[-1]["title"] == "Commande de Mistral"

# refus : la commande ne part pas, l'IA le sait ; « Pour cette conversation » : la suite part sans demander
ran[:] = []
FakeAI.script[:] = [oai(*call("rm -rf /tmp/x")), oai({"content": "D'accord."})]
srv.new_run("pvh_2", "beef0001", srv.ai_provider(srv.ai_state(), OP), local=True)
t = threading.Thread(target=srv.agent_run, args=("pvh_2", "m-a", "SYS", [{"role": "user", "content": "Nettoie"}])); t.start()
answer("pvh_2", "deny"); t.join(5)
assert ran == [] and "refusé" in FakeAI.calls[-1]["body"]["messages"][-1]["content"]
FakeAI.script[:] = [oai(*call("uptime")), oai(*call("free -m", cid="call_2")), oai({"content": "Fini."})]
srv.new_run("pvh_3", "beef0001", srv.ai_provider(srv.ai_state(), OP), local=True)
t = threading.Thread(target=srv.agent_run, args=("pvh_3", "m-a", "SYS", [{"role": "user", "content": "Charge ?"}])); t.start()
answer("pvh_3", "session"); t.join(5)
assert [c for _, _, c in ran] == ["uptime", "free -m"] and len([e for e in srv._runs["pvh_3"]["events"] if e["event"] == "approval.request"]) == 1
try:
    srv.r_approval({"run_id": "pvh_3", "choice": "once", "request_id": "zzz"}); raise AssertionError("demande inconnue acceptée")
except srv.ApiError:
    pass
# sans réponse : refusé au bout du délai ; section Commandes coupée : aucun outil proposé à l'IA
srv.ASK_TIMEOUT, ran[:] = 0.1, []
FakeAI.script[:] = [oai(*call("ls")), oai({"content": "Ok."})]
srv.new_run("pvh_4", None, srv.ai_provider(srv.ai_state(), OP), local=True)
srv.agent_run("pvh_4", "m-a", "SYS", [{"role": "user", "content": "x"}])
assert ran == [] and srv._runs["pvh_4"]["events"][-1]["event"] == "run.completed"
srv.EXEC_ENABLED = False
FakeAI.script[:] = [oai({"content": "Sans outil."})]
srv.new_run("pvh_5", None, srv.ai_provider(srv.ai_state(), OP), local=True)
srv.agent_run("pvh_5", "m-a", "SYS", [{"role": "user", "content": "x"}])
assert "tools" not in FakeAI.calls[-1]["body"]
# fournisseur en panne : réponse close avec le message d'erreur
srv.r_assistant_provider({"id": OP, "preset": "custom", "url": "http://127.0.0.1:9/v1", "key": "sk-mistral-test-0001"})
srv.new_run("pvh_6", None, srv.ai_provider(srv.ai_state(), OP), local=True)
srv.agent_run("pvh_6", "m-a", "SYS", [{"role": "user", "content": "x"}])
assert srv._runs["pvh_6"]["events"][-1]["event"] == "run.failed" and "injoignable" in srv._runs["pvh_6"]["events"][-1]["error"]
# rapport du matin : réponse simple, sans outil
srv.r_assistant_provider({"id": OP, "preset": "custom", "url": BASE_URL + "/v1", "key": "sk-mistral-test-0001"})
FakeAI.script[:] = [_j.dumps({"choices": [{"message": {"role": "assistant", "content": "Tout va bien."}}]})]
assert A.complete(srv.ai_provider(srv.ai_state(), OP), "m-a", "RAPPORT", "Rapport du jour") == "Tout va bien."
assert FakeAI.calls[-1]["body"]["messages"][0]["content"] == "RAPPORT" and "tools" not in FakeAI.calls[-1]["body"]


def sse(*evs):  # flux au format Anthropic
    return "".join(f"event: {e['type']}\ndata: {_j.dumps(e)}\n\n" for e in evs)


def claude_msg(blocks, stop):
    evs = [{"type": "message_start", "message": {"id": "msg_1", "type": "message", "role": "assistant", "model": "claude-opus-5-5", "content": [],
                                                 "stop_reason": None, "stop_sequence": None, "usage": {"input_tokens": 10, "output_tokens": 1}}}]
    for i, (kind, val) in enumerate(blocks):
        if kind == "text":
            evs += [{"type": "content_block_start", "index": i, "content_block": {"type": "text", "text": ""}},
                    {"type": "content_block_delta", "index": i, "delta": {"type": "text_delta", "text": val}}]
        else:
            evs += [{"type": "content_block_start", "index": i, "content_block": {"type": "tool_use", "id": "toolu_1", "name": "run_command", "input": {}}},
                    {"type": "content_block_delta", "index": i, "delta": {"type": "input_json_delta", "partial_json": _j.dumps(val)}}]
        evs.append({"type": "content_block_stop", "index": i})
    return sse(*evs, {"type": "message_delta", "delta": {"stop_reason": stop, "stop_sequence": None}, "usage": {"output_tokens": 20}},
               {"type": "message_stop"})


if A.anthropic is None:
    print("⚠️  SDK anthropic absent (pip install --target app/lib anthropic==2.16.0) : tests Claude sautés")
else:
    # Claude par le SDK : même enquête, secours de refus envoyé aux modèles qui l'acceptent, refus affiché
    srv.EXEC_ENABLED, srv.ASK_TIMEOUT, ran[:] = True, 900, []
    CP = srv.r_assistant_provider({"preset": "claude", "url": BASE_URL, "key": "sk-ant-test-0000-0001"})["id"]
    assert srv.r_assistant_models({"id": CP})["models"] == ["m-b", "m-a"]
    FakeAI.script[:] = [claude_msg([("text", "Je vérifie."), ("tool", {"target": "host", "command": "pct list", "reason": "liste"})], "tool_use"),
                        claude_msg([("text", "Tout tourne.")], "end_turn")]
    srv.new_run("pvh_7", None, srv.ai_provider(srv.ai_state(), CP), local=True)
    t = threading.Thread(target=srv.agent_run, args=("pvh_7", "claude-opus-5-5", "SYS", [{"role": "assistant", "content": "Rapport"},
                                                                                         {"role": "user", "content": "Et maintenant ?"}]))
    t.start(); answer("pvh_7", "once"); t.join(10)
    evs = srv._runs["pvh_7"]["events"]
    assert ran == [("host", None, "pct list")] and evs[-1]["event"] == "run.completed", evs
    assert "".join(e["delta"] for e in evs if e["event"] == "message.delta") == "Je vérifie.\n\nTout tourne."
    c1, c2 = FakeAI.calls[-2:]
    assert c1["path"].startswith("/v1/messages") and c1["auth"].endswith("sk-ant-test-0000-0001") and "server-side-fallback-2026-07-01" in (c1["beta"] or "")
    assert c1["body"]["fallbacks"] == "default" and c1["body"]["system"] == "SYS" and c1["body"]["tools"][0]["eager_input_streaming"] is True
    assert c1["body"]["messages"][0]["role"] == "user" and c1["body"]["cache_control"] == {"type": "ephemeral"}
    res = c2["body"]["messages"][-1]["content"][0]
    assert res["type"] == "tool_result" and res["tool_use_id"] == "toolu_1" and "TOKEN=•••" in res["content"], res
    assert c2["body"]["messages"][-2]["content"][-1]["type"] == "tool_use"
    srv.r_assistant_provider({"id": CP, "preset": "claude", "url": BASE_URL, "fallback": False})
    FakeAI.script[:] = [claude_msg([("text", "Non.")], "refusal")]
    srv.new_run("pvh_8", None, srv.ai_provider(srv.ai_state(), CP), local=True)
    srv.agent_run("pvh_8", "claude-opus-5-5", "SYS", [{"role": "user", "content": "x"}])
    assert "fallbacks" not in FakeAI.calls[-1]["body"] and "a refusé" in srv._runs["pvh_8"]["reply"]["content"]
    FakeAI.script[:] = [_j.dumps({"id": "msg_2", "type": "message", "role": "assistant", "model": "claude-haiku-5-5", "stop_reason": "end_turn",
                                  "stop_sequence": None, "content": [{"type": "text", "text": "Bonjour"}], "usage": {"input_tokens": 1, "output_tokens": 1}})]
    assert A.complete(srv.ai_provider(srv.ai_state(), CP), "claude-haiku-5-5", "S", "U") == "Bonjour"
# chaque conversation garde son fournisseur et son modèle
srv.r_chat_save({"id": "beef0002", "messages": [{"role": "user", "content": "x"}], "ai": {"provider": OP, "model": "m-a"}})
assert srv.r_chat_get({"id": "beef0002"})["ai"] == {"provider": OP, "model": "m-a"}
srv.r_chat_save({"id": "beef0002", "messages": [{"role": "user", "content": "x"}]})
assert srv.r_chat_get({"id": "beef0002"})["ai"] == {"provider": OP, "model": "m-a"}   # un appareil sans sélecteur ne l'efface pas
assert srv._runs["pvh_1"]["reply"]["by"] == "Mistral"
fake.shutdown()
print("assistant ok")

# ---- connexion gardée ouverte : le corps d'une requête refusée ne déborde pas sur la suivante
import http.client
garde, srv.auth_enabled = srv.auth_enabled, lambda: True
web = http.server.ThreadingHTTPServer(("127.0.0.1", 0), srv.Handler)
web.daemon_threads = True
threading.Thread(target=web.serve_forever, daemon=True).start()
JSON_H = {"Content-Type": "application/json"}
for chemin, entetes, attendu in (("/api/logout", JSON_H, 200), ("/api/power", JSON_H, 401), ("/api/login", {"Content-Type": "text/plain"}, 415),
                                 ("/page", JSON_H, 405), ("/api/power", {**JSON_H, "Content-Length": "2000000"}, 413),
                                 ("/api/power", {**JSON_H, "Content-Length": "-1"}, 400),
                                 ("/api/power", {**JSON_H, "Transfer-Encoding": "chunked"}, 400)):
    c = http.client.HTTPConnection("127.0.0.1", web.server_port, timeout=5)
    c.request("POST", chemin, b'{"a": 1}', entetes)
    r = c.getresponse()
    assert r.status == attendu and ("error" in _j.loads(r.read())) == (attendu != 200), (chemin, r.status)
    assert (r.getheader("Connection") == "close") == (attendu in (400, 413)), (chemin, attendu)   # corps non lisible : on raccroche
    c.request("GET", "/api/auth")   # même connexion, sauf si le serveur a annoncé qu'il la fermait
    r = c.getresponse()
    assert r.status == 401 and _j.loads(r.read())["error"] == "Non connecté", (chemin, r.status)
    c.close()
web.shutdown()
srv.auth_enabled = garde
print("connexion ok")
