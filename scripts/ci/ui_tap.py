#!/usr/bin/env python3
"""Finds a node in a uiautomator dump and prints its centre as "x y" (exit 1 when absent).

usage: ui_tap.py <dump.xml> <regex> [--after <regex>] [--index N] [--last] [--exists]
The regex is searched (case-insensitive) in each node's text and content-desc.
--after: only nodes whose top is below the bottom of the first node matching that regex.
"""
import re
import sys
import xml.etree.ElementTree as ET


def main():
    a = sys.argv[1:]
    path, rx = a[0], re.compile(a[1], re.I)
    after = None
    index = 0
    last = False
    i = 2
    while i < len(a):
        if a[i] == "--after":
            after = re.compile(a[i + 1], re.I)
            i += 1
        elif a[i] == "--index":
            index = int(a[i + 1])
            i += 1
        elif a[i] == "--last":
            last = True
        i += 1
    nodes = []
    for n in ET.parse(path).getroot().iter("node"):
        m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds", ""))
        if not m:
            continue
        l, t, r, b = map(int, m.groups())
        if r <= l or b <= t:
            continue
        nodes.append((n.get("text", ""), n.get("content-desc", ""), l, t, r, b))
    floor = 0
    if after:
        for text, desc, l, t, r, b in nodes:
            if after.search(text) or after.search(desc):
                floor = b
                break
        else:
            sys.exit(1)
    hits = [n for n in nodes if (rx.search(n[0]) or rx.search(n[1])) and n[3] >= floor and (after is None or n[3] >= floor)]
    if after:
        # the header itself must not be returned
        hits = [h for h in hits if h[5] > floor or h[3] >= floor]
    if not hits:
        sys.exit(1)
    h = hits[-1] if last else hits[min(index, len(hits) - 1)]
    print((h[2] + h[4]) // 2, (h[3] + h[5]) // 2)


main()
