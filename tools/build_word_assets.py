#!/usr/bin/env python3
"""
Builds the two word assets used by Word Royale:

  app/src/main/assets/valid.json    every word that SCORES (4+ letters, inflections included). Also the
                                    list the generator checks so no straight-line word appears by accident.
  app/src/main/assets/targets.json  curated hidden-word pool: common words, 4-8 letters, no profanity /
                                    violence / drugs / sex (see BLOCKED below). Always a subset of valid.json.

Inputs (pick ONE source for valid.json):
  --hunspell en_US.dic en_US.aff   expands a hunspell dictionary with ITS OWN affix rules (what `unmunch`
                                   does; lower-case stems only, so no proper nouns). Not naive suffixing.
  --wordlist enable1.txt           a plain list, one word per line (ENABLE, SCOWL, ...).
  --common words_old.json          the previous common-word list (JSON array); targets.json is this list
                                   filtered to 4-8 letters, minus BLOCKED, and intersected with valid.json.

Run:  python3 tools/build_word_assets.py --hunspell /usr/share/hunspell/en_US.dic /usr/share/hunspell/en_US.aff \
          --common words_old.json --out app/src/main/assets
Output is sorted and upper-case so the files are byte-identical for identical inputs.
"""
import argparse, json, re, sys

# Whole words (not substrings) kept out of targets.json. valid.json is NOT filtered: any real word still scores.
BLOCKED = set("""
WHORE SEXUAL SEXUALLY NAKED PENIS VAGINA VAGINAL BREAST PERVERT KINKY LUSTFUL RAPIST ASSAULT HARASS
KILL KILLER KILLED KILLING MURDER MURDERER DEATH DEAD DEADLY SUICIDE SUICIDAL MASSACRE TERROR TORTURE TORTURER
BLOOD CORPSE VICTIM SLAVE SLAVERY WARFARE SHOOT SHOOTER SHOOTING GUNMAN SHOTGUN RIFLE PISTOL BOMB WEAPON WEAPONRY KNIFE PENKNIFE
DRUG DRUNK VODKA WHISKEY WHISKY LIQUOR TOBACCO CIGAR SMOKER SMOKING WEED
HELL SATAN SATANIC DEMON DEVIL CURSE
LESBIAN QUEER RETARD MORON MORONIC IDIOT STUPID STUPIDLY DUMB SCUM UGLY TRAMP
""".split())

WORD = re.compile(r'^[A-Z]{4,}$')


def parse_aff(path):
    rules = {'PFX': {}, 'SFX': {}}
    cross = {}
    for line in open(path, encoding='utf-8'):
        p = line.split('#')[0].split()
        if len(p) < 4 or p[0] not in rules:
            continue
        kind, flag = p[0], p[1]
        if len(p) == 4 and p[2] in ('Y', 'N') and p[3].isdigit():       # header: PFX A Y 1
            cross[(kind, flag)] = p[2] == 'Y'
            rules[kind].setdefault(flag, [])
        else:                                                           # rule: SFX D y ied [^aeiou]y
            strip = '' if p[2] == '0' else p[2]
            add = '' if p[3] == '0' else p[3].split('/')[0]
            cond = p[4] if len(p) > 4 else '.'
            rx = re.compile((cond + '$') if kind == 'SFX' else ('^' + cond))
            rules[kind][flag].append((strip, add, rx))
    return rules, cross


def apply_rules(word, flags, kind, rules):
    out = []
    for f in flags:
        for strip, add, rx in rules[kind].get(f, ()):
            if not rx.search(word):
                continue
            if kind == 'SFX':
                if strip and not word.endswith(strip):
                    continue
                out.append((f, word[:len(word) - len(strip)] + add))
            else:
                if strip and not word.startswith(strip):
                    continue
                out.append((f, add + word[len(strip):]))
    return out


def expand_hunspell(dic, aff):
    rules, cross = parse_aff(aff)
    words = set()
    flagged_vulgar = set()
    lines = open(dic, encoding='utf-8').read().split('\n')[1:]          # first line = entry count
    for line in lines:
        line = line.strip()
        if not line:
            continue
        stem, _, flags = line.partition('/')
        flags = flags.split()[0] if flags else ''
        if not stem.islower() or not stem.isalpha() or not stem.isascii() or 'c' in flags:
            continue                                                    # proper nouns, ordinals, compounds-only
        forms = {stem}
        sfx = apply_rules(stem, flags, 'SFX', rules)
        pfx = apply_rules(stem, flags, 'PFX', rules)
        forms.update(w for _, w in sfx)
        forms.update(w for _, w in pfx)
        for pf, pw in pfx:                                              # prefix + suffix, only if both allow it
            if not cross.get(('PFX', pf)):
                continue
            for sf, _ in sfx:
                if not cross.get(('SFX', sf)):
                    continue
                for strip, add, rx in rules['SFX'][sf]:
                    if rx.search(stem) and (not strip or stem.endswith(strip)):
                        forms.add(pw[:len(pw) - len(strip)] + add if strip else pw + add)
        words.update(f.upper() for f in forms)
        if '!' in flags:
            flagged_vulgar.update(f.upper() for f in forms)
    return words, flagged_vulgar


def main():
    ap = argparse.ArgumentParser()
    g = ap.add_mutually_exclusive_group(required=True)
    g.add_argument('--hunspell', nargs=2, metavar=('DIC', 'AFF'))
    g.add_argument('--wordlist', metavar='TXT')
    ap.add_argument('--common', required=True, metavar='JSON')
    ap.add_argument('--out', required=True)
    a = ap.parse_args()

    vulgar = set()
    if a.hunspell:
        raw, vulgar = expand_hunspell(*a.hunspell)
    else:
        raw = {w.strip().upper() for w in open(a.wordlist, encoding='utf-8')}
    dictionary = {w for w in raw if WORD.match(w)}

    common = {w.strip().upper() for w in json.load(open(a.common, encoding='utf-8'))}
    # targets: common words that a real dictionary also knows (drops proper nouns and junk), minus BLOCKED.
    targets = {w for w in common if 4 <= len(w) <= 8 and w in dictionary
               and w not in BLOCKED and w not in vulgar}
    # valid: the dictionary plus everything the old list accepted, so no word that scored before stops scoring.
    valid = dictionary | {w for w in common if WORD.match(w)}
    dropped = sorted(w for w in common if 4 <= len(w) <= 8 and w not in targets)

    for name, data in (('valid.json', valid), ('targets.json', targets)):
        with open(f'{a.out}/{name}', 'w', encoding='utf-8') as f:
            f.write('[' + ',\n'.join(json.dumps(w) for w in sorted(data)) + ']\n')
    print(f'valid.json {len(valid)} words, targets.json {len(targets)} words', file=sys.stderr)
    print('dropped from common list:', ' '.join(dropped), file=sys.stderr)


if __name__ == '__main__':
    main()
