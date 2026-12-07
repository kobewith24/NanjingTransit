"""Apply the 2026-09-10 Runyang stop order to both archived directions."""
from math import cos, radians, hypot

OLD = "扬州·镇扬城际公交线/扬镇旅游专线"
LINE = "扬州·润扬城际旅游专线"


def update(stops, lines, tracks):
    # The published stop at 新北门桥 (AMap BV09462969, converted to WGS84)
    # has the same coordinates as the old 瘦西湖 stop. Keep its old ID for other buses.
    index = {s[0]: i for i, s in enumerate(stops)}
    origin = index["扬州·瘦西湖"]
    if max(abs(a-b) for a,b in zip(stops[origin][1:], (119.427309, 32.402337))) > .00005:
        raise ValueError("Check the New North Gate platform position")
    end = index["扬州·焦山公园"]
    aliases = {}
    # The archived operator prefixes every stop with Yangzhou, even south of the river.
    # Reuse an existing platform only when its coordinates and name both match.
    positions = {tuple(stop): i for i, stop in enumerate(stops)}
    platforms = {origin: "扬州·新北门桥", end: "镇江·焦山风景区"}
    south_bank = {"甘露寺": "甘露寺", "大市口商业城奥特莱斯": "大市口商业城奥特莱斯站",
                  "中山桥": "中山桥八佰伴", "火车站北": "火车站北", "镇江火车站北": "火车站北",
                  "金山公园": "金山公园", "鲇鱼套(金桥大道)": "鲇鱼套(金桥大道)", "鲇鱼套": "鲇鱼套"}
    for line in lines:
        if line[0] == OLD:
            for ident in line[5]:
                name = stops[ident][0].removeprefix("扬州·")
                if name in south_bank:
                    platforms[ident] = "镇江·" + south_bank[name]
    for ident, name in platforms.items():
        stop = (name, *stops[ident][1:])
        if stop not in positions:
            positions[stop] = len(stops)
            stops.append(list(stop))
        aliases[ident] = positions[stop]
    junction = index["镇江·和平路"]
    college = index["扬州·扬州工业职业技术学院北门"]
    campus = index["扬州·南邮通达学院"]
    edges = {(a, b): path for a, b, path in tracks}
    changes = 0
    for line in lines:
        if line[0] != OLD:
            continue
        changes += 1
        ids, lengths, times = line[5:8]
        next_ids = [aliases.get(ids[0], ids[0])]
        next_lengths, next_times = [], []
        for a, b, distance, duration in zip(ids, ids[1:], lengths, times):
            start, finish = aliases.get(a, a), aliases.get(b, b)
            pair = [stops[a][0].split("·", 1)[-1], stops[b][0].split("·", 1)[-1]]
            additions = []
            if "金山公园" in pair and any("火车站北" in n for n in pair):
                additions = [junction]
            if "邗江中专" in pair and "扬州大学扬子津校区东门" in pair:
                additions = [campus, college] if pair[0] == "邗江中专" else [college, campus]
            if additions:
                group = [start, *additions, finish]
                for i, j in zip(group, group[1:]):
                    _, x, y = stops[i]
                    _, lon, lat = stops[j]
                    dist = round(1.25 * 111195 * hypot((x-lon)*cos(radians((lat+y)/2)), y-lat))
                    next_lengths.append(dist)
                    next_times.append(round(dist*3.6/20) + 18)
            else:
                next_lengths.append(distance)
                next_times.append(duration)
                if (a, b) in edges and (start, finish) not in edges:
                    edges[start, finish] = edges[a, b]
                    tracks.append([start, finish, edges[a, b]])
            next_ids.extend([*additions, finish])
        if len(next_ids) != 21:
            raise ValueError("Runyang station sequence has changed")
        line[0] = LINE
        line[1] = stops[next_ids[-1]][0]
        line[3:8] = ["0630", "1830", next_ids, next_lengths, next_times]
    if changes != 2:
        raise ValueError("Expected two archived Runyang directions")
