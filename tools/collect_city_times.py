"""Collect dated public timetable facts from seven city and district directories."""
from concurrent.futures import ThreadPoolExecutor
from datetime import date
import json
import re

from bs4 import BeautifulSoup
import requests

from collect_hubs import CACHE as HUB_CACHE, read as read_station

CACHE = HUB_CACHE.with_name("city-timetables.json")
CITIES = dict(zip(("320100", "321000", "321100", "320400", "341100", "340500", "341800"),
                  ("南京", "扬州", "镇江", "常州", "滁州", "马鞍山", "宣城")))
URL = "https://www.modiauto.com.cn/cx/bus_c{}.html"


def read_page(code):
    response = requests.get(URL.format(code), timeout=15)
    response.raise_for_status()
    soup = BeautifulSoup(response.content, "html.parser")
    stamp = re.search(r"数据时间\D*(20\d\d-\d\d-\d\d)", soup.get_text(" ", strip=True))
    if not stamp:
        raise ValueError("Missing snapshot date")
    day = date.fromisoformat(stamp[1]).isoformat()
    rows = []
    for tr in soup.select("table.bus-list tbody tr"):
        a = tr.select_one("td.col-name a[href]")
        info = tr.select_one(".col-info")
        if a and info and re.fullmatch(r"/cx/bus_\d+\.html", a["href"]):
            rows.append([a.get_text(strip=True), list(info.stripped_strings), a["href"]])
    station_names = {}
    for a in soup.select('a[href]'):
        station = re.fullmatch(r"/cx/bus_s(\d+)\.html", a["href"])
        m = re.fullmatch(r"(.+?)\s*(\d+)\s*条线路", a.get_text(" ", strip=True))
        if station and m:
            name = m[1].strip()
            candidate = (int(m[2]), int(station[1]))
            if name not in station_names or candidate[0] > station_names[name][0]:
                station_names[name] = candidate
    if code in CITIES and not rows or code not in CITIES and not station_names:
        raise ValueError("Missing city route table or district station index")
    ranked = sorted(station_names.values(), key=lambda x: -x[0])
    # Take busy interchange points and sample across the rest of each district's list.
    other = ranked[6:]
    selected = ranked[:6] + other[::max(1, len(other) // 8)][:8]
    districts = set()
    for a in soup.select("a[href]"):
        m = re.fullmatch(r"/cx/bus_c(" + code[:4] + r"\d\d)\.html", a["href"])
        if m and m[1] != code:
            districts.add(m[1])
    return {"date": day, "rows": rows, "districts": sorted(districts), "stations": [s for _, s in selected]}


def refresh():
    saved = json.loads(CACHE.read_bytes()) if CACHE.exists() else {}
    updated = 0
    queue = set(CITIES)
    with ThreadPoolExecutor(max_workers=3) as pool:
        for level in range(2):
            jobs = {code: pool.submit(read_page, code) for code in sorted(queue)}
            queue = set()
            for code, job in jobs.items():
                try:
                    page = job.result()
                    if code not in saved or saved[code]["date"] <= page["date"]:
                        saved[code] = page
                    updated += 1
                except (requests.RequestException, ValueError) as error:
                    print(f"Skipped {code}: {error}")
                if level == 0 and code in saved:
                    queue.update(saved[code]["districts"])
    if not updated or any(code not in saved for code in CITIES):
        raise RuntimeError("Incomplete seven-city collection")
    CACHE.parent.mkdir(parents=True, exist_ok=True)
    temp = CACHE.with_suffix(".new")
    temp.write_text(json.dumps(saved, ensure_ascii=False), encoding="utf8")
    temp.replace(CACHE)
    hubs = {row[2]: row for row in json.loads(HUB_CACHE.read_bytes())} if HUB_CACHE.exists() else {}
    stations = sorted({s for page in saved.values() for s in page.get("stations", [])})
    success = 0
    with ThreadPoolExecutor(max_workers=3) as pool:
        jobs = {station: pool.submit(read_station, station) for station in stations}
        for station, job in jobs.items():
            try:
                row = job.result()
            except (requests.RequestException, ValueError) as error:
                print(f"Skipped station {station}: {error}")
                continue
            if row[2] not in hubs or row[1] >= hubs[row[2]][1]:
                hubs[row[2]] = row
            success += 1
    temp = HUB_CACHE.with_suffix(".city.new")
    temp.write_text(json.dumps(list(hubs.values()), ensure_ascii=False), encoding="utf8")
    temp.replace(HUB_CACHE)
    print(f"Read {success}/{len(stations)} district station pages; {len(hubs)} station pages in archive.")
    print(f"Updated {updated} public pages. Archive has {sum(len(p['rows']) for p in saved.values())} directory rows.")


if __name__ == "__main__":
    refresh()
