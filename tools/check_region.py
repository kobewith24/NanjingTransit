"""Offline-capable regression against a running NanjingTransit instance."""
import argparse
from datetime import datetime, timedelta, timezone
import requests

LOCATIONS = ['总统府', '扬州市图书馆', '镇江·南门汽车客运站', '常州·常州汽车总站',
             '滁州·琅琊山', '马鞍山·马鞍山汽车客运站', '宣城·宣城客运总站']


def instant(iso):
    return datetime.fromisoformat(iso.replace('Z', '+00:00'))


def query(session, url, origin, destination, when):
    response = session.get(url + '/api/routes', params={
        'origin': origin, 'destination': destination, 'maxWalk': 5000,
        'mode': 'forecast', 'departure': when, 'preference': 'fast'
    }, timeout=45)
    response.raise_for_status()
    data = response.json()
    routes = data['routes']
    if not 1 <= len(routes) <= 5:
        raise AssertionError('no path or too many options')
    scores = [(r['seconds'], r['transfers']) for r in routes]
    if scores != sorted(scores):
        raise AssertionError('incorrect ranking')
    for r in routes:
        if not 0 <= r['walkMeters'] <= 5000:
            raise AssertionError('walking budget exceeded')
        cursor = instant(data['asOf'])
        if sum(s['meters'] for s in r['steps'] if s['mode']=='WALK') != r['walkMeters']:
            raise AssertionError('walking total mismatch')
        for i,step in enumerate(r['steps']):
            board, end = instant(step['board']), instant(step['end'])
            if not cursor <= board <= end or (board - cursor).total_seconds() != step['waitSeconds']:
                raise AssertionError('invalid boarding or transfer')
            if step.get('coachConnection') and step['waitSeconds'] < 600:
                raise AssertionError('missing entry buffer')
            if step['mode']=='RAIL':
                rail = step['railConnection']
                if step['waitSeconds'] - rail['entrySeconds'] != rail['spareSeconds'] or rail['spareSeconds'] < 0:
                    raise AssertionError('invalid rail entry time')
                if board.astimezone(timezone(timedelta(hours=8))).date().isoformat() != rail['travelDate']:
                    raise AssertionError('wrong railway boarding date')
                after = r['steps'][i+1]
                if after['line']!='国铁出站' or (instant(after['end']) - end).total_seconds() != rail['exitSeconds']:
                    raise AssertionError('missing rail exit')
            cursor = end
        if instant(r['arrival']) != cursor or (cursor - instant(data['asOf'])).total_seconds() != r['seconds']:
            raise AssertionError('invalid arrival time')
    return round(routes[0]['seconds'] / 60)


def main():
    tomorrow = datetime.now(timezone(timedelta(hours=8))).date() + timedelta(days=1)
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('departure', nargs='?', default=str(tomorrow) + 'T07:30')
    parser.add_argument('--url', default='http://127.0.0.1:8765')
    args = parser.parse_args()
    passed = 0
    with requests.Session() as session:
        for origin in LOCATIONS:
            row = []
            for destination in LOCATIONS:
                if origin == destination:
                    row.append(None)
                    continue
                try:
                    row.append(query(session, args.url.rstrip('/'), origin, destination, args.departure))
                    passed += 1
                except (requests.RequestException, ValueError, AssertionError, KeyError) as error:
                    print(f'{origin} -> {destination}: {error}')
                    row.append(-1)
            print(row)
    print(f'{passed}/42')
    return 0 if passed == 42 else 1


if __name__ == '__main__':
    raise SystemExit(main())
