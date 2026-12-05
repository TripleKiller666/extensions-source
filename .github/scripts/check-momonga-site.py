"""Fail when momon-ga.com stops matching the selectors the MomonGA extension relies on."""

import re
import sys
import time
import urllib.request

from bs4 import BeautifulSoup

BASE = "https://momon-ga.com"
UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"
problems: list[str] = []


def fetch(path: str) -> BeautifulSoup:
    request = urllib.request.Request(BASE + path, headers={"User-Agent": UA, "Referer": BASE + "/"})
    for attempt in range(3):
        try:
            with urllib.request.urlopen(request, timeout=30) as response:
                return BeautifulSoup(response.read(), "html.parser")
        except OSError:
            if attempt == 2:
                raise
            time.sleep(5)


def check(condition: bool, message: str) -> None:
    print(("ok   " if condition else "FAIL ") + message)
    if not condition:
        problems.append(message)


def check_listing(path: str, paginated: bool) -> str | None:
    doc = fetch(path)
    post_list = doc.select_one("div.post-list")
    entries = post_list.select(":scope > a") if post_list else []
    titled = [a for a in entries if a.select_one("span") and a.select_one("span").get_text(strip=True)]
    check(len(titled) >= 10, f"{path}: div.post-list > a with titles ({len(titled)})")
    check(any(a.select_one("div.post-list-image > img") for a in titled), f"{path}: list thumbnails")
    if paginated:
        check(doc.select_one("div.wp-pagenavi > a.nextpostslink") is not None, f"{path}: next page link")
    return titled[0]["href"] if titled else None


first = check_listing("/?s=%20", paginated=True)
check_listing("/popularity/", paginated=False)
check_listing("/fanzine/page/2/", paginated=True)
check_listing("/tag/big-breasts/", paginated=True)

if first:
    detail = fetch(re.sub(r"^https?://[^/]+", "", first))
    check(detail.select_one("#post-data > h1") is not None, "detail: #post-data > h1")
    check(bool(detail.select("#post-tag > div.post-tag-table div.post-tags > a")), "detail: tag tables")
    check(detail.select_one("#post-category a") is not None, "detail: #post-category link")
    check(len(detail.select("#post-hentai img")) >= 1, "detail: #post-hentai images")
    post_time = detail.select_one("#post-time")
    check(
        bool(post_time and re.fullmatch(r"\d{4}年\d{1,2}月\d{1,2}日\d{1,2}時", post_time.get_text(strip=True))),
        "detail: #post-time format",
    )

if problems:
    print(f"\n{len(problems)} check(s) failed; the extension probably needs updating.")
    sys.exit(1)
print("\nAll checks passed.")
