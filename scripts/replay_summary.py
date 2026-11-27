"""Lag and model time of replay journals (ReplayTest), and the cards' translations.

    python3 scripts/replay_summary.py OUT1.jsonl [OUT2.jsonl ...]
"""
import json, sys
for f in sys.argv[1:]:
    E=[json.loads(l) for l in open(f)]
    lags=sorted(x for e in E if e['ev']=='append_chunk' and e['added'] for x in e['lags'])
    mt=[e for e in E if e['ev']=='mt']
    busy=sum(e['ms'] for e in mt)/1000
    print(f"== {f}: words {len(lags)} lag median {lags[len(lags)//2]:.1f} p90 {lags[int(len(lags)*.9)]:.1f} max {lags[-1]:.1f} | calls {len(mt)} model {busy:.0f}s, prompt tok avg {sum(e.get('prompt_tokens',0) for e in mt)/len(mt):.0f}")
    for e in E:
        if e['ev']=='card': print(f"  [{e['reason']}] {e['ru']}")
