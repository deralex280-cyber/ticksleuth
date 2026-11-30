"""Prüft die Übersetzungen von TickSleuth.

- Jeder im Code benutzte Schlüssel (L.tr("…"), L.tr(lang, "…"), Txt.of("…"), K("…") in den HTML-Vorlagen) existiert in
  en_us.json UND de_de.json.
- Beide Sprachdateien haben dieselben Schlüssel.
- Meldet unbenutzte Schlüssel (außer ticksleuth.configuration.* und key.*, die NeoForge/Vanilla selbst benutzen).
- Meldet Java-String-Literale mit deutschen Wörtern/Umlauten außerhalb von Kommentaren (Ziel: keine).

Aufruf: python tools/i18n_check.py [--literals]
"""
import json
import os
import re
import sys

sys.stdout.reconfigure(encoding='utf-8')
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, 'src')
LANG = os.path.join(ROOT, 'src', 'main', 'resources', 'assets', 'ticksleuth', 'lang')
# jedes Literal "ticksleuth.…" im Java-Code gilt als Schlüssel (auch als Enum-Argument), außer Systemeigenschaften
USE = re.compile(r'"(ticksleuth\.[A-Za-z0-9_.\-]*[A-Za-z0-9_\-])"')
NOT_KEYS = ('ticksleuth.mixin.', 'ticksleuth.uiTest', 'ticksleuth.discordTestBase')
PREFIX_USE = re.compile(r'"(ticksleuth\.[A-Za-z0-9_.\-]+\.)"\s*\+')
HTML_USE = re.compile(r"""\bK\(\s*['"]([A-Za-z0-9_.\-]+)['"]""")
LIT = re.compile(r'"((?:[^"\\\n]|\\.)*)"')
GERMAN = re.compile(r'[äöüÄÖÜß]|\b(der|die|das|und|nicht|kein|keine|ist|sind|mit|für|bei|oder|wird|werden|auf|zu|im|ein|eine|einen|'
                    r'Analyse|Bericht|Spieler|läuft|Einstellung|gestartet|beendet|erkannt|Empfehlung|Fehler|Datei|Seite|Zeit)\b')


def load(name):
    with open(os.path.join(LANG, name), encoding='utf-8') as f:
        return json.load(f)


def main():
    en, de = load('en_us.json'), load('de_de.json')
    used, prefixes = {}, set()
    literal_hits = []
    for root, _, files in os.walk(SRC):
        for fn in files:
            p = os.path.join(root, fn)
            rel = os.path.relpath(p, ROOT)
            if fn.endswith('.java'):
                text = open(p, encoding='utf-8').read()
                for m in USE.finditer(text):
                    if not m.group(1).startswith(NOT_KEYS):
                        used.setdefault(m.group(1), rel)
                for m in PREFIX_USE.finditer(text):
                    prefixes.add(m.group(1))
                if '--literals' in sys.argv and 'devtest' not in rel:
                    for n, line in enumerate(text.splitlines(), 1):
                        s = line.strip()
                        if s.startswith(('//', '*', '/*')) or 'LOGGER.debug' in line or 'i18n-ok' in line:
                            continue
                        for lm in LIT.finditer(line):
                            t = lm.group(1)
                            if not t.startswith('ticksleuth.') and GERMAN.search(t):
                                literal_hits.append(f'{rel}:{n}: {t[:90]}')
            elif fn.endswith('.html'):
                text = open(p, encoding='utf-8').read()
                for m in HTML_USE.finditer(text):
                    key = m.group(1)
                    used.setdefault(key if key.startswith('ticksleuth.') else 'ticksleuth.html.' + key, rel)
    problems = 0
    for key, where in sorted(used.items()):
        for name, table in (('en_us', en), ('de_de', de)):
            if key not in table:
                print(f'FEHLT in {name}: {key}  ({where})')
                problems += 1
    for key in sorted(set(en) ^ set(de)):
        print(f'NUR IN EINER DATEI: {key}')
        problems += 1
    unused = [k for k in en if k not in used and not k.startswith(('ticksleuth.configuration.', 'key.'))
              and not any(k.startswith(pfx) for pfx in prefixes)]
    if unused:
        print(f'{len(unused)} unbenutzte Schlüssel (Auszug):')
        for k in unused[:40]:
            print('  ' + k)
    if literal_hits:
        print(f'{len(literal_hits)} Literale mit deutschem Text:')
        for h in literal_hits[:400]:
            print('  ' + h)
    print(f'Schlüssel: {len(en)} (en) / {len(de)} (de), im Code benutzt: {len(used)}, Probleme: {problems}')
    sys.exit(1 if problems else 0)


if __name__ == '__main__':
    main()
