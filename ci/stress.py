#!/usr/bin/env python3
"""
Banc de stimuli d'Arpège : on « pique » l'app sur un vrai Android (émulateur) et on regarde
comment elle réagit. Après CHAQUE stimulus on vérifie ses « terminaisons nerveuses » :
  - plantage (buffer crash de logcat), gel (ANR), processus mort ;
  - état du lecteur (via la session média vue par Android) ;
  - erreurs de lecture remontées par l'app.
Résultat : stress/results.md (+ captures d'écran, logcat), publié dans la branche stress-report.
"""
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

PKG = "fr.bgtube"
ACT = f"{PKG}/.MainActivity"
OUT = "stress"
APK = sys.argv[1] if len(sys.argv) > 1 else "Arpege.apk"
os.makedirs(OUT, exist_ok=True)

results = []          # (nom, ok, détail) ; ok = True / False / None (problème d'environnement)
logs = []             # logcat accumulé, morceau par morceau
crash_seen = 0        # taille du buffer crash déjà analysée
shots = 0


def adb(*args, timeout=90):
    try:
        r = subprocess.run(["adb", *args], capture_output=True, text=True, timeout=timeout)
        return (r.stdout or "") + (r.stderr or "")
    except subprocess.TimeoutExpired:
        return "TIMEOUT"


def sh(cmd, timeout=90):
    return adb("shell", cmd, timeout=timeout)


def pid():
    return sh(f"pidof {PKG}").strip()


STATES = {"0": "aucun", "1": "stoppé", "2": "pause", "3": "lecture", "6": "chargement", "7": "ERREUR", "8": "connexion"}


def player_state():
    """État de la session média d'Arpège vu par Android (lecture / pause / erreur…)."""
    out = sh("dumpsys media_session")
    i = out.find(f"package={PKG}")
    if i < 0:
        return "pas de session", ""
    block = out[i:i + 4000]
    m = re.search(r"state=PlaybackState \{state=(?:[A-Z_]+\()?(\d+)", block)
    meta = re.search(r"metadata:.*?description=([^\n]*)", block)
    st = STATES.get(m.group(1), m.group(1)) if m else "?"
    return st, (meta.group(1).strip() if meta else "")


def nerves(label):
    """Vérifie plantage / gel / processus après un stimulus. Retourne une liste de problèmes."""
    global crash_seen
    problems = []
    crash = adb("logcat", "-d", "-b", "crash")
    if len(crash) > crash_seen:
        new = crash[crash_seen:]
        crash_seen = len(crash)
        if PKG in new:
            problems.append("PLANTAGE :\n```\n" + "\n".join(new.strip().splitlines()[:40]) + "\n```")
    chunk = adb("logcat", "-d", "-v", "time", timeout=120)
    adb("logcat", "-c")
    logs.append(f"\n===== après : {label} =====\n" + chunk)
    nerves.blocked = any(k in chunk for k in ("SignInConfirmNotBot", "LOGIN_REQUIRED", "Got HTML document", "unusual traffic"))
    if f"ANR in {PKG}" in chunk:
        problems.append("GEL (ANR) détecté")
    return problems


def screenshot(name):
    global shots
    shots += 1
    path = f"{OUT}/{shots:02d}-{name}.png"
    with open(path, "wb") as f:
        f.write(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout)
    return path


def ui():
    out = sh("rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml", timeout=60)
    if "ERROR" in out or "idle" in out:
        return None
    xml = sh("cat /sdcard/ui.xml")
    s = xml.find("<?xml")
    try:
        return ET.fromstring(xml[s:]) if s >= 0 else None
    except ET.ParseError:
        return None


def nodes(root, pred):
    if root is None:
        return []
    return [n.attrib for n in root.iter("node") if pred(n.attrib)]


def center(b):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", b))
    return (x1 + x2) // 2, (y1 + y2) // 2


def tap(attrib):
    x, y = center(attrib["bounds"])
    sh(f"input tap {x} {y}")


def ui_stable():
    """uiautomator ne sait pas lire un écran qui bouge sans arrêt (barre de progression) :
    on met la musique en pause le temps de la lecture de l'écran."""
    root = ui()
    if root is None:
        sh("input keyevent 127")
        time.sleep(1.5)
        root = ui()
        ui_stable.paused = True
    return root


def resume_if_paused():
    if getattr(ui_stable, "paused", False):
        sh("input keyevent 126")
        ui_stable.paused = False


def screen_size():
    m = re.search(r"(\d+)x(\d+)", sh("wm size"))
    return (int(m.group(1)), int(m.group(2))) if m else (1080, 2400)


def tap_text(text, contains=False):
    root = ui_stable()
    found = nodes(root, lambda a: (text in a.get("text", "")) if contains else a.get("text") == text)
    found += nodes(root, lambda a: (text in a.get("content-desc", "")) if contains else a.get("content-desc") == text)
    if not found:
        resume_if_paused()
        return False
    tap(found[0])
    resume_if_paused()
    return True


def system_dialogs():
    """Ferme les fenêtres « X ne répond pas » d'AUTRES apps (l'émulateur rame parfois).
    Si c'est Arpège qui ne répond pas, c'est un vrai gel : on le signale."""
    root = ui()
    dialogs = nodes(root, lambda a: "isn't responding" in a.get("text", "") or "ne répond pas" in a.get("text", ""))
    if not dialogs:
        return None
    text = dialogs[0].get("text", "")
    wait = nodes(root, lambda a: a.get("text") in ("Wait", "Attendre"))
    if wait:
        tap(wait[0])
        time.sleep(1)
    return text if "Arpège" in text else None


def step(name, action, expect=None, wait=2):
    """Applique un stimulus, attend, vérifie la réponse attendue + les terminaisons nerveuses."""
    detail = ""
    ok = True
    own_anr = system_dialogs()
    try:
        r = action()
        if r is False:
            ok, detail = False, "action impossible (élément introuvable)"
    except Exception as e:  # noqa
        ok, detail = False, f"exception du script : {e}"
    time.sleep(wait)
    if expect and ok:
        try:
            good, info = expect()
            ok = ok and good
            detail = info
        except Exception as e:  # noqa
            ok, detail = False, f"vérification impossible : {e}"
    probs = nerves(name)
    own_anr = own_anr or system_dialogs()
    if own_anr:
        probs.append("GEL d'Arpège : " + own_anr)
    if not pid():
        probs.append("PROCESSUS MORT")
    if probs:
        ok = False
        detail = (detail + "\n" if detail else "") + "\n".join(probs)
    elif not ok and getattr(nerves, "blocked", False):
        ok = None  # pas un bug de l'app : YouTube refuse l'IP du serveur de test
        detail = "YouTube bloque l'IP du serveur de test (anti-robot) — " + detail
    st, title = player_state()
    results.append((name, ok, detail, f"{st} {('— ' + title) if title else ''}".strip()))
    print({True: "OK  ", False: "KO  ", None: "ENV "}[ok] + name + " | " + st + " | " + detail.replace("\n", " ")[:200], flush=True)
    return ok


def expect_state(*wanted):
    def f():
        st, title = player_state()
        return st in wanted, f"lecteur : {st}" + (f" ({title})" if title else "")
    return f


def wait_state(wanted, timeout):
    t0 = time.time()
    while time.time() - t0 < timeout:
        if player_state()[0] in wanted:
            return True
        time.sleep(2)
    return False


def expect_visible(text, contains=True):
    def f():
        root = ui_stable()
        n = nodes(root, lambda a: (text in a.get("text", "") or text in a.get("content-desc", "")))
        resume_if_paused()
        return bool(n), ("visible : " if n else "introuvable : ") + text
    return f


# ======================================================================================
print("Attente que l'émulateur se calme…", flush=True)
sh("while [ \"$(getprop sys.boot_completed)\" != 1 ]; do sleep 2; done", timeout=300)
time.sleep(45)
system_dialogs()
print("Installation…", flush=True)
print(adb("install", "-r", APK, timeout=300))
sh(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
sh("settings put global window_animation_scale 0; settings put global transition_animation_scale 0; settings put global animator_duration_scale 0")
adb("logcat", "-c")
adb("logcat", "-b", "crash", "-c")

step("Démarrage à froid", lambda: sh(f"am start -W -n {ACT}"), expect_visible("Accueil"), wait=5)
screenshot("accueil")

# --- Recherche par l'interface ---
step("Onglet Recherche", lambda: tap_text("Recherche"), wait=2)
def type_search():
    root = ui()
    fields = nodes(root, lambda a: a.get("class") == "android.widget.EditText")
    if not fields:
        return False
    tap(fields[0])
    time.sleep(1)
    sh("input text 'daft%spunk'")
    time.sleep(1)
    sh("input keyevent 66")
    return True
step("Recherche « daft punk »", type_search,
     lambda: (lambda n: (n > 0, f"{n} résultats"))(len(nodes(ui(), lambda a: a.get("content-desc") == "Options"))),
     wait=12)
screenshot("resultats")

def play_first_result():
    opts = nodes(ui(), lambda a: a.get("content-desc") == "Options")
    if not opts:
        return False
    x1 = int(re.findall(r"\d+", opts[0]["bounds"])[0])
    x, y = center(opts[0]["bounds"])
    sh(f"input tap {x1 // 3} {y}")  # sur le titre, pas sur le bouton ⋮
    return True
sh("input keyevent 111")  # Échap : ferme le clavier s'il est resté ouvert
time.sleep(1)
step("Clavier fermé après la recherche", lambda: True,
     lambda: ("mInputShown=false" in sh("dumpsys input_method"), "clavier " + ("fermé" if "mInputShown=false" in sh("dumpsys input_method") else "ENCORE OUVERT")), wait=1)
step("Lecture du 1er résultat", play_first_result,
     lambda: (wait_state({"lecture"}, 40), "lecture démarrée" if player_state()[0] == "lecture" else f"pas de lecture ({player_state()[0]})"),
     wait=1)

if player_state()[0] != "lecture":
    step("Plan B : lien partagé", lambda: sh(
        f"am start -a android.intent.action.SEND -t text/plain "
        f"--es android.intent.extra.TEXT 'https://www.youtube.com/watch?v=dQw4w9WgXcQ' -n {ACT}"),
        lambda: (wait_state({"lecture"}, 40), f"lecteur : {player_state()[0]}"), wait=1)
screenshot("lecture")

# --- Touches média (casque / Bluetooth / notification) ---
step("Touche pause", lambda: sh("input keyevent 127"), expect_state("pause"), wait=3)
step("Touche lecture", lambda: sh("input keyevent 126"), expect_state("lecture", "chargement"), wait=4)
t_before = player_state()[1]
step("Touche suivant", lambda: sh("input keyevent 87"),
     lambda: (wait_state({"lecture"}, 40), f"avant : {t_before} → après : {player_state()[1]}"), wait=2)
step("Touche précédent (x2)", lambda: (sh("input keyevent 88"), time.sleep(1), sh("input keyevent 88")),
     lambda: (wait_state({"lecture"}, 40), f"lecteur : {player_state()[0]}"), wait=2)

# --- Boutons du mini-lecteur ---
sh(f"am start -n {ACT}")
time.sleep(2)
step("Titre visible dans le mini-lecteur", lambda: True,
     lambda: (lambda t, root: (resume_if_paused() or (bool(t) and bool(nodes(root, lambda a: t[:12] in a.get("text", "")))),
                              f"titre attendu : {t[:40]}"))(player_state()[1].split(",")[0], ui_stable()), wait=1)
step("Bouton ⏭ du mini-lecteur", lambda: tap_text("Suivant"), lambda: (wait_state({"lecture"}, 40), f"lecteur : {player_state()[0]}"), wait=2)
step("Bouton ⏮ du mini-lecteur (x2)", lambda: (tap_text("Précédent"), time.sleep(1), tap_text("Précédent")),
     lambda: (wait_state({"lecture"}, 40), f"lecteur : {player_state()[0]}"), wait=2)
step("Bouton répétition (x3)", lambda: [tap_text("Répéter", contains=True) for _ in range(3)], wait=2)
step("Bouton J'aime", lambda: tap_text("J'aime"), wait=2)

# --- Arrière-plan, veille ---
step("App en arrière-plan (accueil Android) 20 s", lambda: sh("input keyevent 3"), expect_state("lecture", "chargement"), wait=20)
step("Écran éteint 20 s", lambda: sh("input keyevent 223"), expect_state("lecture", "chargement"), wait=20)
sh("input keyevent 224")
step("Mode Doze forcé 25 s", lambda: sh("dumpsys deviceidle force-idle"), expect_state("lecture", "chargement"), wait=25)
sh("dumpsys deviceidle unforce")

# --- Coupure réseau ---
step("Coupure réseau 45 s (Wi-Fi + données)", lambda: (sh("svc wifi disable"), sh("svc data disable")), wait=45)
step("Retour du réseau", lambda: (sh("svc wifi enable"), sh("svc data enable")),
     lambda: (wait_state({"lecture"}, 60), f"lecteur : {player_state()[0]}"), wait=2)
step("Coupure courte x5 (réseau qui clignote)", lambda: [
    (sh("svc wifi disable"), sh("svc data disable"), time.sleep(3), sh("svc wifi enable"), sh("svc data enable"), time.sleep(4))
    for _ in range(5)], lambda: (wait_state({"lecture"}, 60), f"lecteur : {player_state()[0]}"), wait=2)

# --- Interface : rotation, onglets, écrans ---
sh(f"am start -n {ACT}")
time.sleep(2)
step("Rotation paysage / portrait x3", lambda: [
    (sh("settings put system accelerometer_rotation 0"), sh("settings put system user_rotation 1"), time.sleep(2),
     sh("settings put system user_rotation 0"), time.sleep(2)) for _ in range(3)], wait=2)
step("Changement d'onglet rapide x15", lambda: [tap_text(t) for t in ["Accueil", "Recherche", "Bibliothèque"] * 5], wait=2)
step("Bibliothèque → Rapport de diagnostic", lambda: (tap_text("Bibliothèque"), time.sleep(2),
     [sh("input swipe {0} {1} {0} {2} 300".format(screen_size()[0] // 2, screen_size()[1] // 2, screen_size()[1] // 6))
      for _ in range(4)], time.sleep(1), tap_text("Rapport")),
     expect_visible("Rapport de diagnostic"), wait=3)
screenshot("rapport")
sh("input keyevent 4")
step("Accueil → Découverte", lambda: (tap_text("Accueil"), time.sleep(2), tap_text("Découverte")), wait=25)
screenshot("decouverte")

# --- Titre illisible : l'app doit enchaîner, pas se couper ---
step("Lien vers une vidéo inexistante → enchaîne", lambda: sh(
    f"am start -a android.intent.action.SEND -t text/plain "
    f"--es android.intent.extra.TEXT 'https://www.youtube.com/watch?v=aaaaaaaaaaa' -n {ACT}"),
    lambda: (wait_state({"lecture"}, 90), f"lecteur : {player_state()[0]}"), wait=1)

# --- Mémoire ---
step("Pression mémoire (trim)", lambda: (sh(f"am send-trim-memory {PKG} RUNNING_CRITICAL"),), wait=5)  # on vérifie : ni plantage ni mort

# --- Système qui tue l'app pendant la lecture (comme un manque de mémoire) ---
adb("root")
time.sleep(5)
sh(f"am start -n {ACT}")
time.sleep(3)
sh("input keyevent 126")
time.sleep(5)
old = pid()
step("Système tue l'app pendant la lecture", lambda: sh(f"kill -9 {old}") if old else False, wait=5)
results[-1] = (results[-1][0], True, "attendu : processus tué volontairement", results[-1][3])  # pas un bug en soi
step("Relance après mort brutale", lambda: sh(f"am start -W -n {ACT}"),
     expect_visible("Arpège s'est arrêté"), wait=6)
screenshot("apres-mort")

# --- Singe : 2 x 1500 touches au hasard dans l'app ---
for seed in (7, 42):
    def monkey(seed=seed):
        out = sh(f"monkey -p {PKG} -s {seed} --throttle 120 --pct-syskeys 0 --pct-appswitch 0 "
                 f"--pct-anyevent 0 -v 1500", timeout=600)
        with open(f"{OUT}/monkey-{seed}.txt", "w") as f:
            f.write(out)
        if "// CRASH" in out or "NOT RESPONDING" in out:
            raise Exception("le singe a provoqué un plantage / gel (voir monkey-%d.txt)" % seed)
    step(f"Singe (graine {seed}, 1500 touches)", monkey, wait=3)
screenshot("apres-singe")

# ======================================================================================
nerves("fin")
full = "".join(logs)
with open(f"{OUT}/logcat-app.txt", "w") as f:
    keep = ("=====", PKG, "ExoPlayer", "AndroidRuntime", "ANR in", "Caused by")
    f.write("\n".join(l for l in full.splitlines() if any(k in l for k in keep))[-300000:])
with open(f"{OUT}/exit-info.txt", "w") as f:
    f.write(sh(f"dumpsys activity exit-info {PKG}")[:60000])

ok = sum(1 for r in results if r[1] is True)
env = sum(1 for r in results if r[1] is None)
ko = sum(1 for r in results if r[1] is False)
with open(f"{OUT}/results.md", "w") as f:
    f.write(f"# Banc de stimuli : {ok} ✅ · {ko} ❌ · {env} ⚠️ (YouTube bloque le serveur de test)\n\n")
    f.write("| # | Stimulus | Résultat | Lecteur après | Détail |\n|---|---|---|---|---|\n")
    for i, (n, good, d, st) in enumerate(results, 1):
        short = d.split("\n")[0].replace("|", "/")[:120]
        icon = {True: "✅", False: "❌", None: "⚠️"}[good]
        f.write(f"| {i} | {n} | {icon} | {st.replace('|', '/')} | {short} |\n")
    f.write("\n## Détails des échecs\n\n")
    for n, good, d, st in results:
        if good is False:
            f.write(f"### {n}\n{d}\n\n")
print(open(f"{OUT}/results.md").read())
