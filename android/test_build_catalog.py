import gzip
import json
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

import build_catalog


MAL_POSTER = "https://cdn.myanimelist.net/images/anime/1/poster.jpg"
ANILIST_POSTER = "https://s4.anilist.co/file/anilistcdn/media/anime/7/cover.webp"


def mal_row(*ids, picture=MAL_POSTER, extra_sources=()):
    sources = [f"https://myanimelist.net/anime/{mal_id}" for mal_id in ids]
    sources.extend(extra_sources)
    return {"sources": sources, "picture": picture}


class ValidMalIdTests(unittest.TestCase):
    def test_accepts_positive_ascii_decimals(self):
        for value in ("1", "55255", "9223372036854775807"):
            with self.subTest(value=value):
                self.assertTrue(build_catalog.valid_mal_id(value))

    def test_leading_zeros_follow_current_policy(self):
        # The helper accepts leading zeros as long as the string is at most 19
        # characters and its numeric value is in range.
        for value in ("01", "0001", "0" * 18 + "1"):
            with self.subTest(value=value):
                self.assertTrue(build_catalog.valid_mal_id(value))
        self.assertFalse(build_catalog.valid_mal_id("0" * 19 + "1"))

    def test_rejects_empty_non_ascii_digits_and_malformed_values(self):
        for value in ("", "١٢٣", "１２３", "²", "12a", "-1", " 1", "1 "):
            with self.subTest(value=value):
                self.assertFalse(build_catalog.valid_mal_id(value))

    def test_rejects_zero_and_values_at_or_above_two_to_the_63(self):
        for value in (
            "0",
            "000",
            "9223372036854775808",
            str(2**63),
            str(2**63 + 1),
            "9999999999999999999",
            "1" * 20,
        ):
            with self.subTest(value=value):
                self.assertFalse(build_catalog.valid_mal_id(value))


class SourceUrlsTests(unittest.TestCase):
    def test_missing_key_yields_nothing(self):
        self.assertEqual(list(build_catalog.source_urls({})), [])

    def test_non_list_value_yields_nothing(self):
        for value in (None, "https://example.org", {"url": "https://example.org"}, 7, ("a",)):
            with self.subTest(value=value):
                self.assertEqual(list(build_catalog.source_urls({"sources": value})), [])

    def test_yields_only_string_entries_in_order(self):
        sources = [
            "https://myanimelist.net/anime/1",
            None,
            2,
            {"url": "https://anilist.co/anime/3"},
            "https://anilist.co/anime/4",
            ["nested"],
        ]
        self.assertEqual(
            list(build_catalog.source_urls({"sources": sources})),
            ["https://myanimelist.net/anime/1", "https://anilist.co/anime/4"],
        )


class AodPostersTests(unittest.TestCase):
    def posters(self, *rows):
        return build_catalog.aod_posters({"data": list(rows)})

    def test_keeps_single_id_rows_on_allowed_hosts(self):
        rows = (
            mal_row(1, picture=MAL_POSTER),
            mal_row(
                2,
                picture=ANILIST_POSTER,
                extra_sources=["https://anilist.co/anime/2"],
            ),
        )
        self.assertEqual(self.posters(*rows), {"1": MAL_POSTER, "2": ANILIST_POSTER})

    def test_same_id_repeated_in_one_row_is_still_single_id(self):
        self.assertEqual(self.posters(mal_row(6, 6, picture=MAL_POSTER)), {"6": MAL_POSTER})

    def test_drops_row_with_two_different_mal_ids(self):
        self.assertEqual(self.posters(mal_row(1, 2, picture=MAL_POSTER)), {})

    def test_drops_same_mal_id_seen_in_two_rows(self):
        other = "https://cdn.myanimelist.net/images/anime/5/other.jpg"
        self.assertEqual(
            self.posters(mal_row(5, picture=MAL_POSTER), mal_row(5, picture=other)),
            {},
        )

    def test_collision_is_counted_before_filtering_pictures(self):
        self.assertEqual(
            self.posters(mal_row(5, picture=MAL_POSTER), mal_row(5, picture=None)),
            {},
        )

    def test_rejects_disallowed_hosts_and_non_poster_urls(self):
        urls = (
            "https://example.com/images/anime/1/poster.jpg",
            "http://cdn.myanimelist.net/images/anime/1/poster.jpg",
            "https://cdn.myanimelist.net.evil.example/images/anime/1/poster.jpg",
            "https://evil.example/cdn.myanimelist.net/images/anime/1/poster.jpg",
            "https://cdn.myanimelist.net/images/anime/1/poster.gif",
            "https://cdn.myanimelist.net/images/anime/1/poster.jpg?size=large",
            "https://s4.anilist.co/file/anilistcdn/media/manga/1/poster.jpg",
        )
        for url in urls:
            with self.subTest(url=url):
                self.assertEqual(self.posters(mal_row(1, picture=url)), {})

    def test_rejects_placeholder_in_url(self):
        urls = (
            "https://cdn.myanimelist.net/images/anime/placeholder.jpg",
            "https://cdn.myanimelist.net/images/anime/PLACEHOLDER/1.jpg",
            "https://s4.anilist.co/file/anilistcdn/media/anime/PlaceHolder/1.png",
        )
        for url in urls:
            with self.subTest(url=url):
                self.assertEqual(self.posters(mal_row(1, picture=url)), {})

    def test_rejects_dot_and_dot_dot_segments(self):
        urls = (
            "https://cdn.myanimelist.net/images/anime/./1.jpg",
            "https://cdn.myanimelist.net/images/anime/../1.jpg",
            "https://s4.anilist.co/file/anilistcdn/media/anime/a/../1.jpg",
        )
        for url in urls:
            with self.subTest(url=url):
                self.assertEqual(self.posters(mal_row(1, picture=url)), {})

    def test_enforces_512_character_url_limit(self):
        prefix = "https://cdn.myanimelist.net/images/anime/"
        suffix = ".jpg"

        def url_of_length(length):
            return prefix + "a" * (length - len(prefix) - len(suffix)) + suffix

        at_limit = url_of_length(512)
        over_limit = url_of_length(513)
        self.assertEqual(len(at_limit), 512)
        self.assertEqual(len(over_limit), 513)
        self.assertEqual(self.posters(mal_row(1, picture=at_limit)), {"1": at_limit})
        self.assertEqual(self.posters(mal_row(2, picture=over_limit)), {})

    def test_rejects_non_string_picture(self):
        for picture in (None, 123, True, {"url": MAL_POSTER}, [MAL_POSTER]):
            with self.subTest(picture=picture):
                self.assertEqual(self.posters(mal_row(1, picture=picture)), {})


class MainTests(unittest.TestCase):
    def snapshot(self, path):
        data = {
            "repository": "synthetic-catalog",
            "lastUpdate": "2026-49",
            "license": {"name": "CC0", "url": "https://example.org/license"},
            "data": [
                {
                    "sources": [
                        "https://myanimelist.net/anime/1",
                        "https://anilist.co/anime/1",
                    ],
                    "title": "  Alpha   Tale ",
                    "synonyms": ["Alpha Tale", "Beta Tale", "  Beta   Tale ", "", "x" * 161],
                    "animeSeason": {"year": 2020},
                    "episodes": 12,
                    "tags": ["Action"],
                    "picture": MAL_POSTER,
                },
                {
                    "sources": ["https://myanimelist.net/anime/2"],
                    "title": "Beta Show",
                    "synonyms": [],
                    "animeSeason": {"year": None},
                    "episodes": None,
                    "tags": [],
                    "picture": "https://example.com/poster.jpg",
                },
                {
                    "sources": ["https://myanimelist.net/anime/3"],
                    "title": "Hidden Show",
                    "synonyms": [],
                    "animeSeason": {"year": 2001},
                    "episodes": 1,
                    "tags": ["hentai"],
                    "picture": "https://cdn.myanimelist.net/images/anime/3/poster.jpg",
                },
                {
                    "sources": [
                        "https://myanimelist.net/anime/4",
                        "https://myanimelist.net/anime/5",
                    ],
                    "title": "Two Ids",
                    "synonyms": [],
                    "animeSeason": {"year": 2002},
                    "episodes": 2,
                    "tags": [],
                    "picture": "https://cdn.myanimelist.net/images/anime/4/poster.jpg",
                },
                {
                    "sources": ["https://myanimelist.net/anime/6"],
                    "title": "Collision One",
                    "synonyms": [],
                    "animeSeason": {"year": 2003},
                    "episodes": 3,
                    "tags": [],
                    "picture": "https://cdn.myanimelist.net/images/anime/6/one.jpg",
                },
                {
                    "sources": ["https://myanimelist.net/anime/6"],
                    "title": "Collision Two",
                    "synonyms": [],
                    "animeSeason": {"year": 2004},
                    "episodes": 4,
                    "tags": [],
                    "picture": "https://cdn.myanimelist.net/images/anime/6/two.jpg",
                },
                {
                    "sources": ["https://myanimelist.net/anime/7"],
                    "title": "Anilist Cover",
                    "synonyms": [],
                    "animeSeason": {"year": 2005},
                    "episodes": 5,
                    "tags": [],
                    "picture": ANILIST_POSTER,
                },
            ],
        }
        with gzip.open(path, "wt", encoding="utf-8") as out:
            json.dump(data, out)

    def layout(self, root):
        android = root / "android"
        assets = android / "app/src/main/assets"
        assets.mkdir(parents=True)
        script = android / "build_catalog.py"
        shutil.copyfile(HERE / "build_catalog.py", script)
        snapshot = root / "snapshot.json.gz"
        self.snapshot(snapshot)
        return script, snapshot, assets

    def run_script(self, script, cwd, *args):
        return subprocess.run(
            [sys.executable, "-B", str(script), *args],
            cwd=cwd,
            capture_output=True,
            text=True,
        )

    def test_main_writes_tsv_and_posters(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            script, snapshot, assets = self.layout(root)
            proc = self.run_script(script, root, str(snapshot))
            self.assertEqual(proc.returncode, 0, proc.stderr)

            expected_tsv = "\n".join(
                [
                    "# synthetic-catalog 2026-49 CC0 https://example.org/license",
                    "1\t2020\t12\tAlpha Tale\tBeta Tale",
                    "2\t0\t0\tBeta Show",
                    "6\t2003\t3\tCollision One",
                    "6\t2004\t4\tCollision Two",
                    "7\t2005\t5\tAnilist Cover",
                ]
            ) + "\n"
            self.assertEqual(
                (assets / "catalog.tsv").read_text(encoding="utf-8"), expected_tsv
            )

            expected_posters = {"1": MAL_POSTER, "7": ANILIST_POSTER}
            with gzip.open(assets / "catalog.posters.json.gzip", "rt", encoding="utf-8") as data:
                self.assertEqual(json.load(data), expected_posters)

            match = re.fullmatch(
                r"catalog_ids=(\d+) posters=(\d+) raw=(\d+) gzip=(\d+)\n?",
                proc.stdout,
            )
            self.assertIsNotNone(match, proc.stdout)
            self.assertEqual(int(match.group(1)), 4)
            self.assertEqual(int(match.group(2)), 2)
            expected_raw = json.dumps(
                expected_posters, sort_keys=True, separators=(",", ":")
            ).encode()
            self.assertEqual(int(match.group(3)), len(expected_raw))
            self.assertEqual(
                int(match.group(4)),
                (assets / "catalog.posters.json.gzip").stat().st_size,
            )

    def test_main_posters_only_preserves_existing_tsv(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            script, snapshot, assets = self.layout(root)
            tsv = assets / "catalog.tsv"
            existing = (
                "# synthetic-catalog 2026-49 CC0 https://example.org/license\n"
                "7\t2005\t5\tAnilist Cover\n"
            )
            tsv.write_text(existing, encoding="utf-8")

            proc = self.run_script(script, root, "--posters-only", str(snapshot))
            self.assertEqual(proc.returncode, 0, proc.stderr)
            self.assertEqual(tsv.read_text(encoding="utf-8"), existing)
            with gzip.open(assets / "catalog.posters.json.gzip", "rt", encoding="utf-8") as data:
                self.assertEqual(json.load(data), {"7": ANILIST_POSTER})
            self.assertRegex(proc.stdout, r"^catalog_ids=1 posters=1 raw=\d+ gzip=\d+\n$")


if __name__ == "__main__":
    unittest.main()
