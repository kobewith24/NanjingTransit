"""Recognize published time windows, dated seasons and explicit operating-day rules."""
from decimal import Decimal
import re

CLOCK = r"(?:[01]\d|2[0-3]):[0-5]\d"
RANGE = rf"{CLOCK}-{CLOCK}"
SCHEDULE = rf"(?:{RANGE}|{CLOCK}(?:\s+{CLOCK})*)"
BAND = r"约?(\d+)(?:[-~至](\d+))?分钟/趟"
HOLIDAYS = "春节,端午,中秋,元旦,清明,五一,国庆"
DAY = rf"(工作日|周末|{HOLIDAYS}|周[一二三四五六日](?:至周[一二三四五六日]|[一二三四五六日]*))"
PERIOD = r"(?:(\d{1,2})月(\d{1,2})日-(\d{1,2})月(\d{1,2})日\s*)?"
SECTION = re.compile(PERIOD + rf"(?:{DAY}\s*)?({SCHEDULE})(?:\s+{BAND})?")
ALL = ("0101", "1231", "all")


def describe(value):
    if re.fullmatch(RANGE, value):
        return "span", value.replace(":", "")
    items = value.split()
    if items == sorted(set(items)):
        return "times", ",".join(s.replace(":", "") for s in items)
    return None


def normalize_interval(match):
    first, second, extra = match.groups()
    if second and extra:
        return match[0]
    minutes = Decimal(first) * 60 + int(extra or 0)
    high = Decimal(second) * 60 if second else minutes
    if not (0 < minutes <= high and minutes == int(minutes) and high == int(high)):
        return match[0]
    return (str(int(minutes)) if not second else f"{int(minutes)}-{int(high)}") + "分钟/趟"


def weekly_mask(day):
    digits = "一二三四五六日"
    if "至周" in day:
        low, high = (digits.index(part) + 1 for part in day[1:].split("至周"))
        return "".join(str(n) for n in range(low, high + 1))
    return "".join(str(digits.index(v) + 1) for v in day[1:])


def profiles(parts):
    raw = re.sub(r"^(?:运营时间|发车间隔)[:：]\s*", "", parts[0]).strip()
    raw = raw.replace("工作日(周末停运)", "工作日").replace("周末(工作日停运)", "周末")
    exclude_holidays = "节日期间停运" in raw
    raw = raw.replace("节日期间停运", "").strip()
    raw = re.sub(r"(\d+(?:\.\d+)?)(?:[-~至](\d+(?:\.\d+)?))?小时(?:(\d+)分钟)?/趟",
                 normalize_interval, raw)
    band = re.fullmatch(BAND, raw)
    if band:
        value = band[1] + "-" + (band[2] or band[1])
        if len(parts) > 1:
            window = parts[1]
            both = re.fullmatch(rf"周一至周五\s+({RANGE})\s+周六日\s+({RANGE})", window)
            if both:
                if both[1] != both[2]:
                    return [("0101", "1231", mask, "window-band", span.replace(":", "") + "/" + value)
                            for mask, span in zip(("12345", "67"), both.groups())]
                window = both[1]
            if re.fullmatch(RANGE, window):
                return [(*ALL, "window-band", window.replace(":", "") + "/" + value)]
            if re.search("周|月|停运|假", window):
                return []
        return [(*ALL, "band", value)]
    rows = []
    while raw:
        m = SECTION.match(raw)
        if not m:
            return []
        a, b, c, d, day, value, low, high = m.groups()
        first = f"{int(a):02d}{int(b):02d}" if a else ALL[0]
        last = f"{int(c):02d}{int(d):02d}" if c else ALL[1]
        group = {None:"all", "工作日":"work", "周末":"weekend", HOLIDAYS:"holiday"}.get(day)
        if group is None:
            group = weekly_mask(day)
            if not group:
                return []
        if exclude_holidays and group not in ("work", "weekend"):
            if group == "holiday":
                return []
            group = ("1234567" if group == "all" else group) + "-noholiday"
        info = describe(value)
        if not info:
            return []
        kind, data = info
        if kind == "span" and low:
            kind, data = "window-band", data + "/" + low + "-" + (high or low)
        rows.append((first, last, group, kind, data))
        raw = raw[m.end():].strip()
    return rows
