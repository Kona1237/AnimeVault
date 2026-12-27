"""Generate a small, public title index for exact matches during outages."""
import gzip, json, re
from pathlib import Path
import argparse

# Keep collision and URL rules in sync with avk2_bulk.aod_posters.
MAX_POSTER_JSON = 8 * 1024 * 1024
MAX_POSTER_GZIP = 2 * 1024 * 1024
MAL_SOURCE = re.compile(r"https://myanimelist\.net/anime/([1-9][0-9]*)")
POSTER = re.compile(
    r"https://(?:cdn\.myanimelist\.net/images/anime/|s4\.anilist\.co/file/anilistcdn/media/anime/)"
    r"(?:[A-Za-z0-9._-]+/)*[A-Za-z0-9._-]+\.(?:jpg|jpeg|png|webp)"
)


def valid_mal_id(value):
    return (0 < len(value) <= 19 and value.isascii() and value.isdecimal()
            and 0 < int(value) < 2**63)


def source_urls(item):
    sources = item.get("sources")
    if isinstance(sources, list):
        yield from (url for url in sources if isinstance(url, str))


def aod_posters(data):
    """Count collisions before filtering pictures, including multi-ID rows."""
    candidates = {}
    for item in data["data"]:
        keys = {match[1] for url in source_urls(item)
                if (match := MAL_SOURCE.fullmatch(url)) and valid_mal_id(match[1])}
        picture = item.get("picture")
        for key in keys:
            candidates[key] = picture if len(keys) == 1 and key not in candidates else None
    return {key: url for key, url in candidates.items()
            if isinstance(url, str) and len(url) <= 512 and POSTER.fullmatch(url)
            and not {".", ".."}.intersection(url.split("/")) and "placeholder" not in url.lower()}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("snapshot", type=Path)
    parser.add_argument("--posters-only", action="store_true", help="Use the existing TSV without rewriting it")
    args = parser.parse_args()
    with gzip.open(args.snapshot) as source:
        db = json.load(source)
    dest = Path(__file__).parent / "app/src/main/assets/catalog.tsv"
    if not args.posters_only:
        with dest.open("w",encoding="utf-8") as out:
            print("#",db["repository"],db["lastUpdate"],db["license"]["name"],db["license"]["url"],file=out)
            for row in db["data"]:
                ids = {m[1] for url in row["sources"] if (m:=re.fullmatch(r"https://myanimelist.net/anime/([1-9]\d*)",url))}
                if len(ids)!=1 or "hentai" in row["tags"]:
                    continue
                names = dict.fromkeys(" ".join(n.split()) for n in [row["title"], *row["synonyms"]] if n and len(n)<=160)
                if names and next(iter(names))==" ".join(row["title"].split()):
                    print(ids.pop(), row["animeSeason"].get("year") or 0, row["episodes"] or 0, *names, sep="\t", file=out)

    with dest.open(encoding="utf-8") as catalog:
        if next(catalog).split()[2] != db["lastUpdate"]:
            raise ValueError("Catalog and poster snapshot dates differ")
        ids = {line.partition("\t")[0] for line in catalog}

    # Resolve collisions across the entire snapshot before restricting to catalog IDs.
    posters = {key: url for key, url in aod_posters(db).items() if key in ids}
    raw = json.dumps(posters, sort_keys=True, separators=(",", ":")).encode()
    if not posters or len(raw) > MAX_POSTER_JSON:
        raise ValueError("Empty or oversized poster index")
    packed = gzip.compress(raw, compresslevel=9, mtime=0)
    if len(packed) > MAX_POSTER_GZIP:
        raise ValueError("Oversized compressed poster index")
    dest.with_suffix(".posters.json.gzip").write_bytes(packed)
    print(f"catalog_ids={len(ids)} posters={len(posters)} raw={len(raw)} gzip={len(packed)}")


if __name__ == "__main__":
    main()
