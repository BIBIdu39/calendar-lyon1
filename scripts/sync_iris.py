#!/usr/bin/env python3
"""
Script de synchronisation et de conversion de l'emploi du temps IRIS (UT2J - Toulouse).
Télécharge le calendrier depuis la plateforme Moodle IRIS (via lien token ou authentification CAS),
nettoie les données ICS et génère un fichier 'edt.ics' publiable en ligne.
"""

import os
import sys
import re
import html
import requests
from urllib.parse import urljoin, urlsplit

# Configuration par défaut
CAS_LOGIN_URL = "https://authc.univ-toulouse.fr/login?service=https%3A%2F%2Firis.univ-tlse2.fr%2Flogin%2Findex.php"
IRIS_BASE_URL = "https://iris.univ-tlse2.fr"
DEFAULT_OUTPUT = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "static", "edt.ics")

USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
CAS_HOST = "authc.univ-toulouse.fr"
IRIS_HOST = "iris.univ-tlse2.fr"


def request_iris(session, url, method="GET", data=None, headers=None, hosts=(IRIS_HOST, CAS_HOST)):
    """Keep redirects on the institutional HTTPS endpoints and pin login POSTs to CAS."""
    for _ in range(6):
        destination = urlsplit(url)
        if (destination.scheme != "https" or destination.hostname not in hosts
                or destination.port not in (None, 443) or destination.username is not None
                or destination.password is not None or destination.fragment
                or (method == "POST" and destination.hostname != CAS_HOST)):
            raise ValueError("Destination IRIS refusée.")
        response = session.request(method, url, data=data, headers=headers,
                                   allow_redirects=False, timeout=(10, 20))
        if not response.is_redirect:
            response.raise_for_status()
            return response
        url = urljoin(url, response.headers["Location"])
        if response.status_code in (301, 302, 303):
            method, data, headers = "GET", None, None
        response.close()
    raise ValueError("Trop de redirections sur IRIS.")


def clean_html_tags(text: str) -> str:
    """Nettoie les balises HTML et entités HTML dans les descriptions d'événements."""
    if not text:
        return ""
    # Remplace les balises de saut de ligne par un saut de ligne standard
    text = re.sub(r'<br\s*/?>', r'\\n', text, flags=re.IGNORECASE)
    text = re.sub(r'</p>', r'\\n', text, flags=re.IGNORECASE)
    # Supprime toutes les autres balises HTML
    text = re.sub(r'<[^>]+>', '', text)
    # Décode les entités HTML (ex: &eacute;, &amp;)
    text = html.unescape(text)
    # Nettoie les retours à la ligne multiples
    text = re.sub(r'(\\n\s*){3,}', r'\\n\\n', text)
    return text.strip()


def sanitize_ics(raw_ics: str) -> str:
    """
    Nettoie et optimise le fichier .ics retourné par Moodle.
    - Supprime le HTML dans DESCRIPTION
    - Ajoute un nom de calendrier clair
    - Valide la présence des balises iCalendar
    """
    if not raw_ics or "BEGIN:VCALENDAR" not in raw_ics:
        raise ValueError("Le contenu téléchargé n'est pas un fichier iCalendar (.ics) valide.")

    lines = raw_ics.splitlines()
    cleaned_lines = []
    
    has_calname = False

    for line in lines:
        if line.startswith("X-WR-CALNAME:"):
            cleaned_lines.append("X-WR-CALNAME:Emploi du temps UT2J (IRIS)")
            has_calname = True
            continue

        if line.startswith("DESCRIPTION:"):
            prefix, _, desc = line.partition(":")
            cleaned_desc = clean_html_tags(desc)
            cleaned_lines.append(f"{prefix}:{cleaned_desc}")
            continue

        cleaned_lines.append(line)

    result = "\r\n".join(cleaned_lines)

    # Si le calendrier n'a pas encore de nom d'affichage, on l'insère après BEGIN:VCALENDAR
    if not has_calname:
        result = result.replace(
            "BEGIN:VCALENDAR\r\n",
            "BEGIN:VCALENDAR\r\nX-WR-CALNAME:Emploi du temps UT2J (IRIS)\r\nX-WR-TIMEZONE:Europe/Paris\r\n",
            1
        )

    return result


def fetch_via_token_url(token_url: str) -> str:
    """Télécharge l'ICS directement avec l'URL de jeton Moodle."""
    print("[+] Récupération via le flux direct.")
    with requests.Session() as session:
        session.headers["User-Agent"] = USER_AGENT
        return request_iris(session, token_url, hosts=(IRIS_HOST,)).text


def fetch_via_cas_login(username: str, password: str, pscope: str = "ut2") -> str:
    """Se connecte au CAS de Toulouse, puis à IRIS (Moodle) et télécharge le flux calendrier."""
    session = requests.Session()
    session.headers.update({
        "User-Agent": USER_AGENT,
        "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Accept-Language": "fr,fr-FR;q=0.9,en;q=0.8"
    })

    print("[+] Accès à la page de connexion CAS...")
    res = request_iris(session, CAS_LOGIN_URL)

    # Extraction des tokens de sécurité du formulaire CAS
    match_lt = re.search(r'name=["\']lt["\'][^>]+value=["\']([^"\']+)["\']', res.text)
    match_token = re.search(r'name=["\']authenticity_token["\'][^>]+value=["\']([^"\']+)["\']', res.text)
    match_action = re.search(r'<form[^>]+action=["\']([^"\']+)["\']', res.text)

    if not match_token or not match_lt:
        raise RuntimeError("Impossible de trouver les jetons de sécurité (authenticity_token/lt) sur la page CAS.")

    post_url = urljoin(res.url, match_action.group(1)) if match_action else CAS_LOGIN_URL

    login_data = {
        "utf8": "✓",
        "authenticity_token": match_token.group(1),
        "lt": match_lt.group(1),
        "pscope": pscope,
        "username": username,
        "password": password,
        "rememberMe": "1",
        "button": "Me connecter"
    }

    headers = {
        "Origin": "https://authc.univ-toulouse.fr",
        "Referer": res.url,
        "Content-Type": "application/x-www-form-urlencoded"
    }

    print("[+] Tentative de connexion CAS.")
    res_post = request_iris(session, post_url, "POST", login_data, headers)

    if "flash_error" in res_post.text or "incorrect" in res_post.text.lower():
        raise ValueError("Identifiant ou mot de passe incorrect sur le portail CAS UT2J.")

    print("[+] Connexion CAS réussie, validation sur IRIS Moodle...")

    # Téléchargement de l'export calendrier Moodle
    export_url = f"{IRIS_BASE_URL}/calendar/export_execute.php?preset_what=all&preset_time=recentupcoming"
    print("[+] Téléchargement du calendrier IRIS.")
    cal_res = request_iris(session, export_url)

    # Si Moodle nous renvoie vers une page HTML au lieu d'un fichier ICS
    if "BEGIN:VCALENDAR" not in cal_res.text:
        # Essai alternatif : chercher l'URL d'export sur calendar/export.php
        print("[!] Format ICS non détecté directement, tentative de récupération de l'URL d'export...")
        export_page = request_iris(session, f"{IRIS_BASE_URL}/calendar/export.php")
        match_url = re.search(r'(https://iris\.univ-tlse2\.fr/calendar/export_execute\.php[^\s"\'<>]+)', export_page.text)
        if match_url:
            real_url = html.unescape(match_url.group(1))
            print("[+] Lien d'export IRIS trouvé.")
            cal_res = request_iris(session, real_url, hosts=(IRIS_HOST,))

    return cal_res.text


def main():
    token_url = os.getenv("IRIS_CALENDAR_URL")
    username = os.getenv("IRIS_USERNAME")
    password = os.getenv("IRIS_PASSWORD")
    pscope = os.getenv("IRIS_PSCOPE", "ut2")
    output_path = os.getenv("OUTPUT_PATH", DEFAULT_OUTPUT)

    print("========================================")
    print("   Synchronisateur Calendrier UT2J IRIS   ")
    print("========================================")

    raw_ics = ""

    if token_url:
        print("[*] Mode sélectionné : URL directe (Token Moodle)")
        raw_ics = fetch_via_token_url(token_url)
    elif username and password:
        print("[*] Mode sélectionné : Authentification automatique CAS UT2J")
        raw_ics = fetch_via_cas_login(username, password, pscope)
    else:
        print("[-] ERREUR : Aucune méthode de configuration trouvée.")
        print("    Veuillez définir soit 'IRIS_CALENDAR_URL', soit 'IRIS_USERNAME' et 'IRIS_PASSWORD'.")
        sys.exit(1)

    print("[+] Nettoyage et formatage des événements...")
    cleaned_ics = sanitize_ics(raw_ics)

    # Sauvegarde dans le dossier static
    os.makedirs(os.path.dirname(output_path), exist_ok=True)
    with open(output_path, "w", encoding="utf-8") as f:
        f.write(cleaned_ics)

    print(f"[OK] Calendrier enregistre avec succes dans : {output_path}")

    # Si le dossier build/ existe (SvelteKit build), on y copie egalement le fichier
    build_dir = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "build")
    if os.path.exists(build_dir):
        build_output = os.path.join(build_dir, "edt.ics")
        with open(build_output, "w", encoding="utf-8") as f:
            f.write(cleaned_ics)
        print(f"[OK] Copie synchronisee dans : {build_output}")


if __name__ == "__main__":
    try:
        main()
    except Exception:
        print("[-] Impossible de synchroniser le calendrier IRIS.", file=sys.stderr)
        sys.exit(1)
