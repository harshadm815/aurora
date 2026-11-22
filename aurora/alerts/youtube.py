"""
Your channel's public view counts from the YouTube Data API v3, with an API key (no sign-in, so no
7-day expiry). Through AURORA's internet gate (component "YouTube"). Each check costs a few of the
10,000 units YouTube gives a project per day: channels 1, a page of 50 uploads 1, 50 videos' stats 1.
"""

from __future__ import annotations

import re

import httpx

from aurora.alerts.rules import Video

API = "https://www.googleapis.com/youtube/v3"
MAX_VIDEOS = 200


class YouTubeError(Exception):
    pass


def _store():
    from aurora.config import settings
    from aurora.email.secrets import SecretFile
    return SecretFile(settings.YOUTUBE_FILE)


def load() -> dict:
    """{"api_key", "channel_id", "channel_title"} or {} (encrypted with Windows' per-user encryption)."""
    try:
        return _store().load() or {}
    except Exception:
        return {}


def save(config: dict) -> None:
    _store().save(config)


def forget() -> None:
    _store().delete()


class YouTubeClient:
    def __init__(self, api_key: str, http: httpx.Client):
        self.key = api_key
        self.http = http

    def _get(self, path: str, **params) -> dict:
        try:
            response = self.http.get(f"{API}/{path}", params={**params, "key": self.key}, timeout=20)
        except httpx.HTTPError as error:
            raise YouTubeError(f"Couldn't reach YouTube ({type(error).__name__}).")
        if response.status_code == 400 and "API key not valid" in response.text:
            raise YouTubeError("YouTube says the API key isn't valid.")
        if response.status_code == 403:
            reason = ""
            try:
                reason = response.json()["error"]["errors"][0].get("reason", "")
            except (ValueError, KeyError, IndexError, TypeError):
                pass
            raise YouTubeError("YouTube's daily limit is used up; it resets at midnight Pacific time."
                               if reason in ("quotaExceeded", "dailyLimitExceeded") else
                               "YouTube refused the key: is \"YouTube Data API v3\" enabled for the project, and is the "
                               "key allowed to use it?")
        if response.status_code != 200:
            raise YouTubeError(f"YouTube answered {response.status_code}.")
        return response.json()

    def find_channel(self, text: str) -> dict:
        """Your channel from its handle (@name), its id (UC…), or a youtube.com link to either."""
        text = text.strip()
        match = re.search(r"(UC[\w-]{22})", text)
        if match:
            items = self._get("channels", part="snippet", id=match.group(1)).get("items", [])
        else:
            handle = re.search(r"@?([\w.\-]{3,})/?$", text.rstrip("/").split("youtube.com/")[-1])
            if not handle:
                raise YouTubeError("Give your channel's handle (like @mychannel) or its link.")
            items = self._get("channels", part="snippet", forHandle="@" + handle.group(1).lstrip("@")).get("items", [])
        if not items:
            raise YouTubeError("YouTube has no channel with that handle or id.")
        return {"channel_id": items[0]["id"], "channel_title": items[0]["snippet"]["title"]}

    def stats(self, channel_id: str) -> tuple[int, list[Video]]:
        """(the channel's total views, its latest uploads with their views)."""
        items = self._get("channels", part="statistics,contentDetails", id=channel_id).get("items", [])
        if not items:
            raise YouTubeError("The channel wasn't found.")
        total = int(items[0]["statistics"].get("viewCount", 0))
        uploads = items[0]["contentDetails"]["relatedPlaylists"]["uploads"]
        ids, page = [], None
        while len(ids) < MAX_VIDEOS:
            params = {"part": "contentDetails", "playlistId": uploads, "maxResults": 50}
            if page:
                params["pageToken"] = page
            data = self._get("playlistItems", **params)
            ids += [item["contentDetails"]["videoId"] for item in data.get("items", [])]
            page = data.get("nextPageToken")
            if not page:
                break
        videos = []
        for start in range(0, len(ids), 50):
            data = self._get("videos", part="statistics,snippet", id=",".join(ids[start:start + 50]))
            for item in data.get("items", []):
                videos.append(Video(item["id"], item["snippet"]["title"], int(item["statistics"].get("viewCount", 0))))
        return total, videos
