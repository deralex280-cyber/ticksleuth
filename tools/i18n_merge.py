"""Fügt Übersetzungen aus einer TSV-Datei (Schlüssel<TAB>Englisch<TAB>Deutsch) in en_us.json und de_de.json ein.

Aufruf: python tools/i18n_merge.py <batch.tsv> [--replace]
- Zeilen mit '#' am Anfang und Leerzeilen werden übersprungen.
- Ein vorhandener Schlüssel wird nur mit --replace überschrieben (sonst Fehler, wenn der Text abweicht).
- Prüft, dass Englisch und Deutsch dieselben Platzhalter in derselben Reihenfolge haben (für Umstellungen: %1$s, %2$s …).
"""
import json
import os
import re
import sys

sys.stdout.reconfigure(encoding='utf-8')
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
LANG = os.path.join(ROOT, 'src', 'main', 'resources', 'assets', 'ticksleuth', 'lang')
SPEC = re.compile(r'%(?:(\d+)\$)?[-#+ 0,(]*\d*(?:\.\d+)?([a-zA-Z%])')


def specs(text):
    out = []
    for m in SPEC.finditer(text):
        if m.group(2) == '%':
            continue
        out.append((m.group(1) or '', m.group(2)))
    return out


def check(key, en, de):
    a, b = specs(en), specs(de)
    positional = any(p for p, _ in a) or any(p for p, _ in b)
    if positional:
        if sorted(a) != sorted(b):
            return f'{key}: Platzhalter verschieden: {a} / {b}'
    elif a != b:
        return f'{key}: Platzhalter verschieden: {a} / {b}'
    # einzelnes % ohne Platzhalter (muss %% sein), wenn der Text Platzhalter hat
    for t in (en, de):
        stripped = SPEC.sub('', t)
        if '%' in stripped:
            return f'{key}: einzelnes % – als %% schreiben: {t!r}'
    return None


def load(name):
    with open(os.path.join(LANG, name), encoding='utf-8') as f:
        return json.load(f)


def save(name, data):
    with open(os.path.join(LANG, name), 'w', encoding='utf-8', newline='\n') as f:
        json.dump(data, f, ensure_ascii=False, indent=2)
        f.write('\n')


def main():
    batch = sys.argv[1]
    replace = '--replace' in sys.argv
    en, de = load('en_us.json'), load('de_de.json')
    errors, added, changed = [], 0, 0
    with open(batch, encoding='utf-8') as f:
        for n, line in enumerate(f, 1):
            line = line.rstrip('\n').rstrip('\r')
            if not line.strip() or line.lstrip().startswith('#'):
                continue
            parts = line.split('\t')
            if len(parts) != 3:
                errors.append(f'Zeile {n}: erwartet 3 Spalten, gefunden {len(parts)}: {line[:80]!r}')
                continue
            # nur den Schlüssel trimmen – Leerzeichen am Anfang/Ende der Texte sind oft gewollt (" bei %s", "Ort: ")
            key, e, d = parts[0].strip(), parts[1], parts[2]
            # die zwei Zeichen \n in der TSV-Datei stehen für einen Zeilenumbruch
            e, d = e.replace('\\n', '\n'), d.replace('\\n', '\n')
            msg = check(key, e, d)
            if msg:
                errors.append(f'Zeile {n}: {msg}')
                continue
            for table, text in ((en, e), (de, d)):
                old = table.get(key)
                if old is not None and old != text and not replace:
                    errors.append(f'Zeile {n}: {key} existiert schon mit anderem Text ({old!r})')
            if any(m.startswith(f'Zeile {n}:') for m in errors):
                continue
            if key in en:
                if en[key] != e or de.get(key) != d:
                    changed += 1
            else:
                added += 1
            en[key] = e
            de[key] = d
    if errors:
        print('FEHLER – nichts geschrieben:')
        for m in errors:
            print('  ' + m)
        sys.exit(1)
    save('en_us.json', en)
    save('de_de.json', de)
    print(f'ok: {added} neu, {changed} geändert, gesamt {len(en)} Schlüssel')


if __name__ == '__main__':
    main()
