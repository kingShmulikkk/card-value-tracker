"""Builds the Japanese card list and price history for Card value tracker.

Source: TCGCSV, a free daily copy of TCGplayer's catalogue (category 85, Pokemon Japan). Its guidelines
ask for one sync a day, a named User-Agent and a short pause between requests, and for apps to read
a saved copy instead of TCGCSV itself. That saved copy is what this script writes.

Usage: python3 japan.py OLD_FOLDER NEW_FOLDER
"""
import datetime as dt, json, os, pathlib, re, subprocess, sys, tempfile, time, urllib.request

BASE, CAT = 'https://tcgcsv.com', 85
OLD, NEW = pathlib.Path(sys.argv[1]) / 'ja', pathlib.Path(sys.argv[2]) / 'ja'
# Which printing stands for the card when TCGplayer lists several
ORDER = ['Normal', 'Holofoil', 'Unlimited', 'Unlimited Holofoil', '1st Edition', '1st Edition Holofoil', 'Reverse Holofoil']
BACKFILL = [1, 2, 3, 5, 7, 10, 14, 21, 30, 45, 60, 90]


def get(path, raw=False):
    for turn in range(4):
        try:
            req = urllib.request.Request(BASE + path, headers={'User-Agent': 'CardValueTracker/1.0.0'})
            with urllib.request.urlopen(req, timeout=60) as r:
                body = r.read()
            time.sleep(0.12)
            return body if raw else json.loads(body)
        except Exception as e:
            print('retry', path, e, flush=True)
            time.sleep(5 * (turn + 1))
    raise SystemExit('Could not fetch ' + path)


def rank(row):
    n = row.get('subTypeName') or ''
    return ORDER.index(n) if n in ORDER else len(ORDER)


def best(rows):
    """{product: price} from recent sales, and {product: price} of the cheapest offer where there are no sales."""
    sold, ask, seen = {}, {}, {}
    for r in rows:
        seen.setdefault(r['productId'], []).append(r)
    for pid, rs in seen.items():
        rs.sort(key=rank)
        m = next((r['marketPrice'] for r in rs if r.get('marketPrice')), None)
        if m:
            sold[pid] = round(m, 2)
        else:
            low = next((r['lowPrice'] for r in rs if r.get('lowPrice')), None)
            if low:
                ask[pid] = round(low, 2)
    return sold, ask


def archive(day):
    """Prices of one past day. Used only on the very first run."""
    with tempfile.TemporaryDirectory() as t:
        f = os.path.join(t, 'a.7z')
        open(f, 'wb').write(get(f'/archive/tcgplayer/prices-{day}.ppmd.7z', True))
        subprocess.run(['7z', 'x', '-y', '-o' + t, f, f'{day}/{CAT}/*'], check=True, stdout=subprocess.DEVNULL)
        return {p.parent.name: best(json.loads(p.read_text())['results'])[0] for p in pathlib.Path(t, day, str(CAT)).glob('*/prices')}


def keep(days, today):
    """Every day for 40 days, then one a week, for 13 months."""
    out, week = [], None
    for d in days:
        age = (today - dt.date.fromisoformat(d)).days
        w = dt.date.fromisoformat(d).isocalendar()[:2]
        if age <= 40 or (age <= 400 and w != week):
            out.append(d)
        week = w
    return out


def at(days, prices, day, slack=4):
    """Price on that day, or up to `slack` days before."""
    lo = (day - dt.timedelta(days=slack)).isoformat()
    for d, p in zip(reversed(days), reversed(prices)):
        if d <= day.isoformat():
            return p if d >= lo else None
    return None


def main():
    stamp = get('/last-updated.txt', True).decode().strip()
    today = dt.date.fromisoformat(stamp[:10])
    old = json.loads((OLD / 'all.json').read_text()) if (OLD / 'all.json').exists() else None
    if old and old['day'] == today.isoformat() and os.environ.get('GITHUB_EVENT_NAME') == 'schedule':
        print('Already have', stamp)
        return
    past = {}
    if not old:
        for n in BACKFILL:
            day = (today - dt.timedelta(days=n)).isoformat()
            try:
                past[day] = archive(day)
                print('archive', day, len(past[day]), flush=True)
            except (Exception, SystemExit) as e:
                print('no archive for', day, e, flush=True)
    NEW.mkdir(parents=True)
    sets, cards = [], []
    for g in get(f'/tcgplayer/{CAT}/groups')['results']:
        gid = g['groupId']
        items = get(f'/tcgplayer/{CAT}/{gid}/products')['results']
        sold, ask = best(get(f'/tcgplayer/{CAT}/{gid}/prices')['results'])
        rows = []
        for p in items:
            x = {e['name']: e['value'] for e in p.get('extendedData', [])}
            if 'Number' in x or ('Rarity' in x and x['Rarity'] != 'Code Card'):
                rows.append((p['productId'], p['name'], x.get('Number', ''), x.get('Rarity', '')))
        if not rows:
            continue
        f = OLD / f'{gid}.json'
        prev = json.loads(f.read_text()) if f.exists() else {'d': [], 'p': {}}
        hist = {d: {k: v[i] for k, v in prev['p'].items() if v[i]} for i, d in enumerate(prev['d'])}
        for d, all_ in past.items():
            hist[d] = {str(k): v for k, v in all_.get(str(gid), {}).items()}
        hist[today.isoformat()] = {str(k): v for k, v in sold.items()}
        days = keep(sorted(hist), today)
        series = {}
        for pid, *_ in rows:
            v = [hist[d].get(str(pid)) for d in days]
            if any(v):
                series[str(pid)] = v
        (NEW / f'{gid}.json').write_text(json.dumps({'d': days, 'p': series}, separators=(',', ':')))
        value = 0
        for pid, name, no, rar in rows:
            v = series.get(str(pid), [])
            now = sold.get(pid) or at(days, v, today, 30)
            value += now or 0
            cards.append([pid, gid, name, no, rar, now or 0] + [at(days, v, today - dt.timedelta(days=n)) or 0 for n in (1, 7, 30)] + ([ask[pid]] if not now and pid in ask else []))
        sets.append([gid, g.get('abbreviation') or '', g['name'], g['publishedOn'][:10], len(rows), round(value)])
        print(gid, g['name'], len(rows), round(value), flush=True)
    if len(cards) < (len(old['cards']) * 0.9 if old else 5000):
        raise SystemExit(f'Only {len(cards)} cards: keeping the previous data')
    (NEW / 'all.json').write_text(json.dumps({'day': today.isoformat(), 'sets': sets, 'cards': cards}, ensure_ascii=False, separators=(',', ':')))
    (NEW.parent / 'README.md').write_text('Japanese card list and prices for Card value tracker, updated daily.\n\nPrices: TCGplayer, through TCGCSV (https://tcgcsv.com). Not affiliated with either.\n')
    print(len(sets), 'sets,', len(cards), 'cards')


main()
