#!/usr/bin/env python3
"""Fill model_catalog.json sha256 fields from Hugging Face LFS oids.

HEAD each huggingface.co resolve URL with redirects blocked and read
X-Linked-ETag. bindx-dev URLs and failed lookups are left unchanged.
Does not rewrite size_bytes or size_text.
"""

import json
import urllib.error
import urllib.request
from pathlib import Path

CATALOG = Path(__file__).resolve().parents[1] / "bindx-ui" / "src" / "main" / "assets" / "catalog" / "model_catalog.json"
HEX = set("0123456789abcdef")


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def eligible(url):
    return (
        isinstance(url, str)
        and url.startswith("https://huggingface.co/")
        and "/bindx-dev/" not in url
    )


def normalize(raw):
    if not raw:
        return None
    hex_ = raw.strip().strip('"').lower()
    if hex_.startswith("sha256:"):
        hex_ = hex_[len("sha256:"):]
    if len(hex_) == 64 and all(c in HEX for c in hex_):
        return hex_
    return None


def linked_etag(url, opener):
    req = urllib.request.Request(
        url,
        method="HEAD",
        headers={"User-Agent": "bindx-catalog-identity"},
    )
    try:
        with opener.open(req, timeout=30) as resp:
            headers = resp.headers
    except urllib.error.HTTPError as err:
        headers = err.headers
        if err.code not in (200, 301, 302, 303, 307, 308):
            raise
    if headers is None:
        return None
    return normalize(headers.get("X-Linked-ETag"))


def attach(obj, cache, opener, stats):
    url = obj.get("download_url") or obj.get("url")
    if not eligible(url):
        if isinstance(url, str) and url.startswith("http"):
            stats["skipped"] += 1
        return
    if url not in cache:
        try:
            cache[url] = linked_etag(url, opener)
        except Exception as err:
            cache[url] = None
            stats["failed"].append("%s (%s)" % (url, err))
    digest = cache[url]
    if digest is None:
        stats["missing"] += 1
        return
    if obj.get("sha256") != digest:
        obj["sha256"] = digest
        stats["wrote"] += 1
    else:
        stats["kept"] += 1


def main():
    text = CATALOG.read_text(encoding="utf-8")
    data = json.loads(text)
    opener = urllib.request.build_opener(NoRedirect)
    cache = {}
    stats = {"wrote": 0, "kept": 0, "skipped": 0, "missing": 0, "failed": []}

    for model in data.get("models", []):
        attach(model, cache, opener, stats)
        package = model.get("package") if isinstance(model.get("package"), dict) else {}
        files = package.get("files") or model.get("files") or []
        for item in files:
            if isinstance(item, dict):
                attach(item, cache, opener, stats)
        for variant in model.get("variants") or []:
            if not isinstance(variant, dict):
                continue
            attach(variant, cache, opener, stats)
            for item in variant.get("package", {}).get("files", []) if isinstance(variant.get("package"), dict) else []:
                if isinstance(item, dict):
                    attach(item, cache, opener, stats)
            for item in variant.get("files") or []:
                if isinstance(item, dict):
                    attach(item, cache, opener, stats)

    updated = json.dumps(data, indent=2, ensure_ascii=False) + "\n"
    if updated != text:
        CATALOG.write_text(updated, encoding="utf-8", newline="\n")
    print(
        "wrote %d kept %d skipped %d missing %d failed %d"
        % (stats["wrote"], stats["kept"], stats["skipped"], stats["missing"], len(stats["failed"]))
    )
    for line in stats["failed"]:
        print("FAIL", line)


if __name__ == "__main__":
    main()
