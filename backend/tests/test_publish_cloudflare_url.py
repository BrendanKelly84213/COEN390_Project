import unittest

from scripts.publish_cloudflare_url import (
    _watch_lines,
    build_stream_urls,
    extract_tunnel_url,
    publish_stream_url,
)


class _FakeDocument:
    def __init__(self, documents, path):
        self._documents = documents
        self._path = path

    def set(self, data, merge=False):
        if merge:
            self._documents.setdefault(self._path, {}).update(data)
        else:
            self._documents[self._path] = dict(data)


class _FakeCollection:
    def __init__(self, documents, path):
        self._documents = documents
        self._path = path

    def document(self, document_id):
        return _FakeDocument(self._documents, f"{self._path}/{document_id}")


class _FakeBatch:
    def __init__(self):
        self._ops = []

    def set(self, ref, data, merge=False):
        self._ops.append((ref, data, merge))

    def commit(self):
        for ref, data, merge in self._ops:
            ref.set(data, merge=merge)


class _FakeClient:
    def __init__(self):
        self.documents = {}
        self.batches = 0

    def collection(self, name):
        return _FakeCollection(self.documents, name)

    def batch(self):
        self.batches += 1
        return _FakeBatch()


class PublishCloudflareUrlTests(unittest.TestCase):
    def test_extracts_trycloudflare_url_from_cloudflared_banner(self) -> None:
        lines = [
            "2026-12-01T19:30:00Z INF +--------------------------------------------------------------------------------------------+",
            "2026-12-01T19:30:00Z INF |  Your quick Tunnel has been created! Visit it at (it may take some time to be reachable):  |",
            "2026-12-01T19:30:00Z INF |  https://compared-meetup-contractors-demographic.trycloudflare.com                         |",
            "2026-12-01T19:30:00Z INF +--------------------------------------------------------------------------------------------+",
        ]
        found = [extract_tunnel_url(line) for line in lines]
        self.assertEqual(
            found,
            [
                None,
                None,
                "https://compared-meetup-contractors-demographic.trycloudflare.com",
                None,
            ],
        )

    def test_build_stream_urls_appends_cam_path_and_hls_playlist(self) -> None:
        stream_url, hls_url, base_url = build_stream_urls(
            "https://compared-meetup-contractors-demographic.trycloudflare.com",
            "/cam/",
        )
        self.assertEqual(
            stream_url,
            "https://compared-meetup-contractors-demographic.trycloudflare.com/cam/",
        )
        self.assertEqual(
            hls_url,
            "https://compared-meetup-contractors-demographic.trycloudflare.com/cam/index.m3u8",
        )
        self.assertEqual(
            base_url,
            "https://compared-meetup-contractors-demographic.trycloudflare.com",
        )

    def test_publishes_to_settings_and_optional_terrariums_in_one_batch(self) -> None:
        client = _FakeClient()
        published = publish_stream_url(
            client,
            "SERVER_TS",
            "https://fresh-tunnel-url.trycloudflare.com",
            path="/cam/",
            terrarium_ids=["t1"],
        )
        self.assertEqual(
            published, "https://fresh-tunnel-url.trycloudflare.com/cam/"
        )
        self.assertEqual(client.batches, 1)
        self.assertEqual(
            client.documents["settings/livestream"]["url"],
            "https://fresh-tunnel-url.trycloudflare.com/cam/",
        )
        self.assertEqual(
            client.documents["settings/livestream"]["hls_url"],
            "https://fresh-tunnel-url.trycloudflare.com/cam/index.m3u8",
        )
        self.assertEqual(
            client.documents["terrariums/t1"]["livestream_url"],
            "https://fresh-tunnel-url.trycloudflare.com/cam/",
        )

    def test_watch_lines_deduplicates_identical_urls_and_updates_on_change(self) -> None:
        client = _FakeClient()
        lines = [
            "INF starting tunnel\n",
            "INF | https://first-tunnel.trycloudflare.com |\n",
            "INF | https://first-tunnel.trycloudflare.com |\n",
            "INF | https://second-tunnel.trycloudflare.com |\n",
        ]
        _watch_lines(
            lines,
            client,
            "SERVER_TS",
            path="/cam/",
            document_path="settings/livestream",
            terrarium_ids=[],
            echo=False,
        )
        self.assertEqual(client.batches, 2)
        self.assertEqual(
            client.documents["settings/livestream"]["url"],
            "https://second-tunnel.trycloudflare.com/cam/",
        )


if __name__ == "__main__":
    unittest.main()
