#!/usr/bin/env python3
"""Asks a Stalker portal for some films, without Cobalt TV, and says whether
what its stream server sends for each is the same video.

    python3 compare_films.py https://portal.example.com/stalker_portal/c/ 00:1A:79:12:34:56 958371 960755

The numbers are films' ids, as Diagnostics shows them (movie_id, or "id" in a
create_link answer). For a portal that checks the box's IDs, put them after
the films, as they are under Edit portal, More:

    sn=… device_id=… device_id2=… signature=…

It prints no link, token or MAC, so what it says can be
passed on. Needs Python 3.6 and nothing else.
"""
import hashlib
import json
import re
import sys
import urllib.error
import urllib.parse
import urllib.request

MAG = ("Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) "
       "MAG200 stbapp ver: 2 rev: 250 Safari/533.3")


def get(url, headers, limit=2 << 20):
    """The address that answered in the end, and the first of what it said."""
    with urllib.request.urlopen(urllib.request.Request(url, headers=headers), timeout=30) as r:
        return r.geturl(), r.read(limit)


class Portal:
    def __init__(self, url, mac, ids):
        base = re.sub(r"/c/?$", "", url.strip().rstrip("/"))
        self.headers = {
            "User-Agent": MAG,
            "X-User-Agent": "Model: MAG250; Link: WiFi",
            "Cookie": "mac=%s; stb_lang=en; timezone=Etc%%2FUTC" % urllib.parse.quote(mac.upper(), safe=""),
            "Referer": base + "/c/",
        }
        for path in ("/server/load.php", "/portal.php", "/stalker_portal/server/load.php"):
            self.api = base + path
            try:
                token = self.ask(type="stb", action="handshake", token="").get("token")
            except (OSError, ValueError, AttributeError):
                continue
            if token:
                self.headers["Authorization"] = "Bearer " + token
                if "device_id" in ids:
                    ids.setdefault("device_id2", ids["device_id"])
                said = (self.ask(type="stb", action="get_profile", hd="1", stb_type="MAG250", **ids) or {}).get("msg") or ""
                if re.search(r"mismatch|conflict", said, re.I):
                    # Asked again and again, a portal may lock the account.
                    sys.exit("The portal knows this MAC by other device IDs than the ones given: %s" % said)
                return
        sys.exit("No portal answered there, or it would not let this MAC in.")

    def ask(self, **params):
        params["JsHttpRequest"] = "1-xml"
        _, body = get(self.api + "?" + urllib.parse.urlencode(params), self.headers)
        return json.loads(body.decode("utf-8", "replace"))["js"]

    def link(self, film):
        """A link to a film as Cobalt TV gets one: by its id, or else by its first file."""
        cmds = ["/media/%s.mpg" % film]
        files = self.ask(type="vod", action="get_ordered_list", movie_id=film, season_id="0", episode_id="0", category="*", genre="*", p="1")
        cmds += [f["cmd"] for f in (files or {}).get("data") or [] if "/media/file_" in str(f.get("cmd"))][:1]
        for cmd in cmds:
            js = self.ask(type="vod", action="create_link", cmd=cmd, series="", forced_storage="", disable_ad="0", download="0")
            url = re.sub(r"^\w+\s+", "", (js or {}).get("cmd") or "")
            if url.startswith("http"):
                return url
        return None


def video(url, headers):
    """(what tells this video from another, a line about it) of what a link leads to."""
    at, body = get(url, headers)
    server = urllib.parse.urlsplit(at).netloc
    for _ in range(3):
        if not body.startswith(b"#EXTM3U"):
            break
        lines = [l.strip() for l in body.decode("utf-8", "replace").splitlines() if l.strip()]
        names = [l for l in lines if not l.startswith("#")]
        lengths = [float(x) for x in re.findall(r"#EXTINF:([\d.]+)", "\n".join(lines))]
        if not names:
            return None, "an empty playlist from " + server
        at, body = get(urllib.parse.urljoin(at, names[0]), headers)
        if lengths:
            said = "%d min %d s in %d pieces, from %s" % (sum(lengths) // 60, sum(lengths) % 60, len(lengths), server)
            return (tuple(lengths), hashlib.sha256(body).hexdigest()), said
    return hashlib.sha256(body).hexdigest(), "a file, from " + server


def main():
    ids = dict(a.split("=", 1) for a in sys.argv[3:] if "=" in a)
    films = [a for a in sys.argv[3:] if "=" not in a]
    if len(films) < 2 or set(ids) - {"sn", "device_id", "device_id2", "signature"}:
        sys.exit(__doc__)
    portal = Portal(sys.argv[1], sys.argv[2], ids)
    ways = {
        "as Cobalt TV asks": {"User-Agent": MAG, "Cookie": portal.headers["Cookie"]},
        "with no MAC sent": {"User-Agent": MAG},
        "as VLC asks": {"User-Agent": "VLC/3.0.20 LibVLC/3.0.20"},
    }
    for way, headers in ways.items():
        print("\n%s:" % way)
        seen = []
        for film in films:
            try:
                url = portal.link(film)
                if not url:
                    print("  film %s: the portal gave no link" % film)
                    continue
                key, said = video(url, headers)
                print("  film %s: %s" % (film, said))
                if key:
                    seen.append(key)
            except urllib.error.HTTPError as e:
                print("  film %s: HTTP %d" % (film, e.code))
            except (OSError, ValueError) as e:
                print("  film %s: no answer (%s)" % (film, type(e).__name__))
        if len(seen) > 1:
            print("  => " + ("THE SAME VIDEO" if len(set(seen)) == 1 else "DIFFERENT VIDEOS" if len(set(seen)) == len(seen) else "SOME THE SAME"))


if __name__ == "__main__":
    main()
