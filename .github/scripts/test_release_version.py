import unittest
from unittest.mock import patch

from release_version import published_code, read_code


def release(tag, date, code, *, draft=False):
    return {
        "tag_name": tag, "published_at": date, "prerelease": tag.startswith("ocr-"),
        "draft": draft, "assets": [{"name": "versionCode.txt", "size": 4, "id": code}],
    }


class ReleaseVersionTest(unittest.TestCase):
    @patch("release_version.gh_bytes", side_effect=lambda path, *_: path.split("/")[-1].encode())
    def test_higher_code_wins_even_if_another_channel_published_later(self, _):
        items = [
            release("ocr-v16-12-1", "2026-12-11", 546),
            release("v2.0.83", "2026-12-12", 540),
            release("v2.0.84", "2026-12-13", 600, draft=True),
        ]
        self.assertEqual((546, "ocr-v16-12-1"), published_code(items))
        items.append(release("v2.0.85", "2026-12-14", 550))
        self.assertEqual((550, "v2.0.85"), published_code(items))

    def test_missing_stable_baseline_blocks_publication(self):
        with self.assertRaises(SystemExit):
            published_code([release("ocr-v16-2-1", "2026-12-12", 546)])

    def test_invalid_metadata_blocks_publication(self):
        for data in (b"0", b"1.2", b"-7", b"2100000000", b""):
            with self.subTest(data=data), patch("release_version.gh_bytes", return_value=data):
                with self.assertRaises(SystemExit):
                    read_code(release("v2.0.83", "2026-12-12", 540))


if __name__ == "__main__":
    unittest.main()
