"""Refresh public hub page observations and keep the last usable response per URL."""
from concurrent.futures import ThreadPoolExecutor
import json
from pathlib import Path
import re

from bs4 import BeautifulSoup
import requests

HUB_IDS = (
    484078, 23105, 34668, 34669, 47023, 55739, 83134, 103210,
    122142, 122148, 158643, 164268, 175358, 215767, 224402, 227011,
    247175, 247178, 250778, 261111, 267150, 346469, 427103, 437400,
    534145, 577137, 585402, 666087, 717472, 757165, 790222, 815170,
    859588, 917008, 942409, 994509, 1002269, 1041870, 1045929, 1058829,
    1083087, 1158300, 1261728, 2195247, 2206737, 2971919, 432633, 404794,
    1271963, 122143, 1117704, 1046717, 935328, 83130, 755880, 854985,
    264706, 683301, 261116, 172340, 42592, 267084, 90741, 503896,
)
CACHE = Path(__file__).resolve().parents[1] / ".cache/sources/hubs.json"


def read(station):
    url = f"https://www.modiauto.com.cn/cx/bus_s{station}.html"
    response = requests.get(url, timeout=20)
    response.raise_for_status()
    soup = BeautifulSoup(response.content, "html.parser")
    stamp = re.search(r"数据时间\D*(20\d\d-\d\d-\d\d)", soup.get_text(" ", strip=True))
    rows = []
    for tr in soup.select("tr"):
        cells = tr.find_all("td")
        if len(cells) == 2 and tr.a:
            rows.append([cell.get_text(strip=True) for cell in cells])
    if not stamp or not rows or not soup.title:
        raise ValueError("Missing date, title or station table")
    return [soup.title.get_text(strip=True), stamp[1], url, rows]


def refresh():
    previous = {r[2]: r for r in json.loads(CACHE.read_bytes())} if CACHE.exists() else {}
    updated = 0
    with ThreadPoolExecutor(max_workers=3) as pool:
        jobs = {station: pool.submit(read, station) for station in HUB_IDS}
        for station, job in jobs.items():
            try:
                row = job.result()
            except (requests.RequestException, ValueError) as error:
                print(f"Skipped station {station}: {error}")
                continue
            if row[2] not in previous or previous[row[2]][1] <= row[1]:
                previous[row[2]] = row
                updated += 1
    if not updated:
        raise RuntimeError("No usable hub responses")
    CACHE.parent.mkdir(parents=True, exist_ok=True)
    tmp = CACHE.with_suffix(".new")
    tmp.write_text(json.dumps(list(previous.values()), ensure_ascii=False), encoding="utf8")
    tmp.replace(CACHE)
    print(f"Updated {updated} station pages, {len(previous)} retained.")


if __name__ == "__main__":
    refresh()
