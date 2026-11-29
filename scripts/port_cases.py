"""Cases for the Kotlin port (app/src/test/resources/port_cases.json): the desktop functions run on the texts of the
desktop tests, alone and in random pairs. PortCasesTest checks that the Kotlin port gives the same answers.

    python3 scripts/port_cases.py DESKTOP_REPO app/src/test/resources/test_vocabulary.json app/src/test/resources/port_cases.json [PRIVATE.json]

No call journal goes in: their texts are call content and stay on the phone. PRIVATE.json (a vocabulary file,
not in the repo): texts with any of its words are left out, so names in the desktop tests stay out too.
"""
import ast, glob, json, os, random, sys
desktop, vocabulary, target = sys.argv[1:4]
private = set()
if len(sys.argv) > 4:
    for e in json.load(open(sys.argv[4]))['entries']:
        private |= {v for k, v in e.items() if k in ('he', 'ru', 'en', 'source', 'target') and isinstance(v, str) and len(v) >= 3}
sys.path.insert(0, os.path.join(desktop, 'src'))
from hebrew_live import menu_words, weekday_guard as wg, number_guard as ng, vocabulary as voc
from hebrew_live import append_live as al, clause_mt as cm, cli
wg._HE_DAY_WORD = ('יום', 'ימים', 'ימי')   # the port's one change, see WeekdayGuard.HE_DAY_WORD

HE = lambda s: any('א' <= c <= 'ת' for c in s)
RU = lambda s: any('Ѐ' <= c <= 'ӿ' for c in s)
he, ru, pairs = set(), set(), []
for f in glob.glob(os.path.join(desktop, 'tests', 'test_*.py')):
    try: tree = ast.parse(open(f).read())
    except Exception: continue
    for node in ast.walk(tree):
        if isinstance(node, ast.Constant) and isinstance(node.value, str) and 0 < len(node.value) < 400:
            v = node.value
            if any(p in v for p in private): continue
            if HE(v) and not RU(v): he.add(v)
            elif RU(v) and not HE(v): ru.add(v)
he, ru = sorted(he), sorted(ru)
rng = random.Random(7)
for _ in range(1500):
    pairs.append((rng.choice(he), rng.choice(ru)))
entries = [voc.Entry(**e) for e in json.load(open(vocabulary))['entries']]
out = []
def add(fn, args, value): out.append(dict(fn=fn, args=args, out=value))
for s in he:
    add('menu.fix', [s], menu_words.fix(s))
    add('menu.button', [s], menu_words.button(s.split(' ')))
    add('menu.awaited', [s], menu_words.number_awaited(s))
    add('wg.hebrewDays', [s], [list(x) for x in wg.hebrew_days(s)])
    add('voc.heard', [s], [list(x) for x in voc.heard(entries, s, 'ru')])
    add('lt.hasWords', [s], al.has_words(s))
    add('lt.speech', [s], al.speech(s))
    add('lt.repeatRun', [s], cli.repeat_run(s))
for s in ru:
    add('wg.russianDays', [s], [[d, c, m.start()] for d, c, m in wg._russian_days(s)])
    add('lt.asEnded', [s], al.as_ended(s))
    add('lt.balance', [s], al.balance_quotes(s.split()))
    add('lt.saysSomething', [s], al.says_something(s))
for h, r in pairs:
    t, issues = wg.fix(h, r)
    add('wg.fix', [h, r, 0], [t, [list(i) for i in issues]])
    k = len(r) // 2
    t, issues = wg.fix(h, r, k)
    add('wg.fix', [h, r, k], [t, [list(i) for i in issues]])
    add('wg.relative', [h, r], [list(x) for x in wg.relative_days(h, r)])
    add('ng.check', [h, r], [list(i) for i in ng.check(h, r, 'he', 'ru')])
    w = r.split()
    for cut in {0, len(w) // 2, max(0, len(w) - 2)}:
        shown, new = ' '.join(w[:cut]), w[cut:]
        add('wg.unheard', [h, shown, new], wg.unheard(h, shown, new))
        add('ng.unheard', [h, shown, new], ng.unheard(h, shown, new, 'he', 'ru'))
        add('lt.runaway', [w[:cut], new, h], cm.runaway(w[:cut], new, h))
for a, b in zip(ru, ru[1:] + ru[:1]):
    add('lt.changed', [a, b], al.changed_piece(a, b, 'ru'))
for r in ru:
    w = r.split(); rng.shuffle(w)
    add('lt.changed', [r, ' '.join(w)], al.changed_piece(r, ' '.join(w), 'ru'))
# loops
for base in ['и снова и снова повторяю это', 'нажмите один нажмите один нажмите один нажмите один', 'без лишних слов']:
    w = (base + ' ') * 5
    add('lt.runaway', [[], w.split(), 'שלום'], cm.runaway([], w.split(), 'שלום'))
    add('lt.repeatRun', [w], cli.repeat_run(w))
json.dump(out, open(target, 'w'), ensure_ascii=False)
print(len(out), 'cases', len(he), 'he', len(ru), 'ru', len(pairs), 'pairs')
