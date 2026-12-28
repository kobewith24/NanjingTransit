"""Local replay of authored import fixtures. No ticket writes, ticket orders or live timetable calls."""
from pathlib import Path
import argparse
import collections
import hashlib
import json
import time
import requests

ROOT=Path(__file__).resolve().parents[1]
OLD=dict(name='面试',place='总统府',at='2026-12-14T18:15',advance=15,duration=30)
KEYS={'ticket': ('number','from','to','date','departure','arrival'),
      'notice': ('at','place','advance','duration'),
      'change': ('at','place','advance','duration')}


def main():
    cli=argparse.ArgumentParser(description=__doc__)
    cli.add_argument('--port',type=int,default=8765)
    cli.add_argument('--extra',action='store_true',help='Use the additional 16 examples')
    cli.add_argument('--rules-only',action='store_true')
    cli.add_argument('--output',type=Path,default=Path('.runtime/itinerary-extraction.json'))
    args=cli.parse_args()
    path=ROOT/'tools'/('itinerary_extra.jsonl' if args.extra else 'itinerary_cases.jsonl')
    fixtures=[json.loads(line) for line in path.read_text(encoding='utf8').splitlines()]
    assert len({x['id'] for x in fixtures})==len(fixtures)
    base=f'http://127.0.0.1:{args.port}/api/itineraries'
    s=requests.Session();s.trust_env=False
    current=s.get(base+'/config',timeout=5).json()
    if not args.rules_only and not current['ai']:
        cli.error('Use -AI for an optional local Qwen comparison, or specify --rules-only.')
    rows=[]
    for case in fixtures:
        kind=case['kind']
        for policy in (['rules'] if kind=='ticket' or args.rules_only else ['rules','automatic','model']):
            data={'kind':kind,'text':case['text'],'archive':True,'useAi':policy!='rules','forceAi':policy=='model',
                  'previous':OLD if kind=='change' else None}
            start=time.monotonic()
            r=s.post(base+'/import',json=data,timeout=90)
            ms=round(1000*(time.monotonic()-start))
            result=r.json()
            observed={k:v['value'] for k,v in result.get('fields',{}).items() if k in KEYS[kind]}
            diff={k:{'want':case['expected'].get(k),'got':observed.get(k)}
                  for k in KEYS[kind] if case['expected'].get(k)!=observed.get(k)}
            ok=r.ok and not diff
            row={'id':case['id'],'kind':kind,'policy':policy,'usedAi':result.get('usedAi',False),
                 'status':r.status_code,'ms':ms,'fields':observed,'differences':diff,'ok':ok}
            rows.append(row)
            if not ok: print('mismatch',row['id'],row['policy'],diff,result.get('message',''),flush=True)
    counts=collections.defaultdict(lambda:{'n':0,'exact':0,'usedAi':0})
    for row in rows:
        entry=counts[row['kind']+'-'+row['policy']]
        entry['n']+=1
        entry['exact']+=int(row['ok'])
        entry['usedAi']+=int(row['usedAi'])
    print(dict(counts))
    summary={'scope':'synthetic regression, no user logs or OCR. Exact match over evaluated slots, excluding the descriptive activity name.',
             'fixtureSha256':hashlib.sha256(path.read_bytes().replace(b'\r\n',b'\n')).hexdigest(),
             'counts':counts,'rows':rows}
    args.output.parent.mkdir(exist_ok=True,parents=True)
    args.output.write_text(json.dumps(summary,ensure_ascii=False,indent=2)+'\n',encoding='utf8')


if __name__=='__main__':
    main()
