"""Refresh dated departures from public ticket pages. Run from any directory."""
import argparse
import csv
import json
import os
import tempfile
from collections import defaultdict
from datetime import date, datetime, timedelta, timezone
from pathlib import Path

import requests
from bs4 import BeautifulSoup

ROOT = Path(__file__).resolve().parents[1] / "src/main/resources"
CALENDAR = ROOT / "static/coach-calendar.tsv"
FIELDS = ("乘车日期", "线路", "发车", "起价（元）", "采集日期", "来源")
# Station names on these city-pair pages, keyed to the route geometry in coaches.json.
STATIONS = {
    "扬州西站": "扬州西", "南京南站": "南京南", "南京客运南站": "南京南",
    "南京南": "南京南", "南京汽车客运站": "小红山", "南京葛塘站": "葛塘",
    "高淳站": "高淳站", "溧水汽车总站": "溧水总站", "常州汽车总站": "常州总站",
    "常州总站": "常州总站", "常州花园汽车站": "常州花园", "南京禄口机场": "禄口机场",
    "郎溪长途汽车站": "郎溪", "含山汽车站": "含山", "常州奔牛机场站": "奔牛机场",
    "丹徒行政服务中心站": "丹徒", "宣城客运总站（龙川路）": "宣城总站",
    "镇江汽车站": "镇江汽车站", "高邮汽车客运站": "高邮", "仪征汽车站": "仪征",
}


def refresh(calendar):
    routes = json.loads((ROOT / "network/coaches.json").read_bytes())
    today = datetime.now(timezone(timedelta(hours=8))).date()
    pages = defaultdict(set)
    for route in routes:
        if route["source"].startswith("https://m.ctrip.com/html5/bus/schedule/"):
            pages[route["source"]].add(route["line"])

    rows = []
    if calendar.exists():
        with calendar.open(encoding="utf-8", newline="") as src:
            rows = list(csv.reader(src, delimiter="\t"))[1:]

    added = 0
    for url, known_lines in sorted(pages.items()):
        response = requests.get(url, timeout=20)
        response.raise_for_status()
        state = BeautifulSoup(response.content, "html.parser").find("script", id="__NEXT_DATA__")
        listings = json.loads(state.string)["props"]["pageProps"]["initialState"]["list"]
        if not listings:
            raise ValueError(f"Empty page, keeping previous calendar: {url}")
        page_dates = set()
        trips = {}
        for item in listings:
            day = date.fromisoformat(item["fromDate"])
            if abs((day - today).days) > 31:
                raise ValueError(f"Unexpected travel date at {url}: {day}")
            page_dates.add(day.isoformat())
            start = STATIONS.get(item["fromStationName"])
            end = STATIONS.get(item["toStationName"])
            line = f"{start}—{end}（购票）"
            if line not in known_lines:
                continue
            departure = datetime.strptime(item["fromTime"], "%H:%M").strftime("%H:%M")
            price = item["fullPrice"]
            if not isinstance(price, (int, float)) or price < 0:
                raise ValueError(f"Invalid fare for {line}")
            key = day.isoformat(), line, departure
            trips[key] = min(price, trips.get(key, price))
        if not trips or page_dates != {key[0] for key in trips}:
            raise ValueError(f"Missing matched station pairs for one or more page dates at {url}")
        # Replace that page's complete snapshot for the dates it actually returned.
        rows = [r for r in rows if not (r[5] == url and r[0] in page_dates)]
        rows.extend([*k, str(price), today.isoformat(), url] for k, price in trips.items())
        added += len(trips)

    calendar.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", newline="", delete=False,
                                     dir=calendar.parent) as temp:
        writer = csv.writer(temp, delimiter="\t", lineterminator="\n")
        writer.writerow(FIELDS)
        writer.writerows(sorted(rows))
    os.replace(temp.name, calendar)
    print(f"Updated {added} dated departures from {len(pages)} pages; {len(rows)} rows in calendar.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--local", action="store_true", help="Write a runtime overlay for run.ps1")
    args = parser.parse_args()
    refresh(ROOT.parents[2] / "data/coach-calendar.tsv" if args.local else CALENDAR)
