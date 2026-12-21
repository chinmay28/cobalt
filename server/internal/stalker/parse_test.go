package stalker

import "testing"

func TestParseGenresReadIDsOfEitherTypeAndSkipTheBroken(t *testing.T) {
	genres, err := parseGenres(js(t, "genres.json"))
	noError(t, err)
	equal(t, genres, []Genre{
		{ID: "*", Title: "All"},
		{ID: "10", Title: "News", Number: 1},
		{ID: "11", Title: "Sports"},
	})
}

func TestParseChannelsReadLeniently(t *testing.T) {
	page, err := parseChannelPage(js(t, "all_channels.json"))
	noError(t, err)
	var channelIDs []string
	for _, c := range page.channels {
		channelIDs = append(channelIDs, c.ID)
	}
	equal(t, channelIDs, []string{"203", "101", "102"})
	news := page.channels[1]
	equal(t, news.Number, 1)
	equal(t, news.GenreID, "10")
	equal(t, news.Logo, "", "a relative logo is dropped")
	equal(t, page.channels[0].Logo, "http://example.invalid/logos/203.png")
	isTrue(t, page.hasTotal, "a total")
	equal(t, page.total, 3)
}

func TestParseShortEPGInOrderInMilliseconds(t *testing.T) {
	epg := parseShortEPG(js(t, "short_epg.json"))
	equal(t, titles(epg), []string{"Evening News", "Late Bulletin"})
	equal(t, epg[0].StartMillis, int64(1_700_000_000_000))
	equal(t, epg[0].Description, "")
}

func TestPlayableURLTakesPlayerPrefixesOff(t *testing.T) {
	for _, c := range []struct{ cmd, url string }{
		{"ffmpeg http://a/b.ts", "http://a/b.ts"},
		{"auto http://a/b.m3u8", "http://a/b.m3u8"},
		{"FFMPEG   http://a/b", "http://a/b"},
		{"ffrt2 http://a/b", "http://a/b"},
		{"http://a/b", "http://a/b"},
		{"rtmp://a/b", "rtmp://a/b"},
	} {
		t.Run(c.cmd, func(t *testing.T) {
			equal(t, PlayableURL(c.cmd), c.url)
		})
	}
}

func TestPlayableURLOfACmdWithoutAURLIsNone(t *testing.T) {
	equal(t, PlayableURL("ffmpeg "), "")
	equal(t, PlayableURL("ffmpeg /ch/1"), "")
}

func TestParseLinkLimitIsTooManyConnections(t *testing.T) {
	_, err := parseLink(js(t, "create_link_limit.json"))
	wantKind(t, err, TooManyConnections)
	// The portal's own refusal for one channel is no stream, not an unreadable answer.
	_, err = parseLink(value(t, `{"id":"","cmd":"","error":"nothing_to_play"}`))
	wantDetail(t, err, NoStream, "nothing_to_play")
}

func TestParseProfileStatuses(t *testing.T) {
	account, err := parseProfile(js(t, "profile_ok.json"), "e")
	noError(t, err)
	equal(t, account.WatchdogSeconds, 120)

	_, err = parseProfile(js(t, "profile_blocked.json"), "e")
	wantKind(t, err, MacNotRegistered)
	_, err = parseProfile(js(t, "profile_expired.json"), "e")
	wantKind(t, err, AccountExpired)
	_, err = parseProfile(js(t, "profile_device_mismatch.json"), "e")
	wantDetail(t, err, DeviceMismatch, "Device conflict - device_id mismatch")
	_, err = parseProfile(value(t, "null"), "e")
	wantKind(t, err, MacNotRegistered)
}

func TestReadReplyEnvelopes(t *testing.T) {
	r, err := readReply(401, nil)
	noError(t, err)
	isTrue(t, r.unauthorized, "a 401")

	r, err = readReply(200, []byte("Authorization failed."))
	noError(t, err)
	isTrue(t, r.unauthorized, "Authorization failed in plain text")

	_, err = readReply(500, nil)
	equal(t, wantKind(t, err, HTTP).Code, 500)

	_, err = readReply(200, []byte("<html>"))
	wantKind(t, err, Malformed)

	isTrue(t, emptyPayload(payload(t, `{"js":""}`)), "an empty string is no payload")
	isFalse(t, emptyPayload(payload(t, `{"js":[]}`)), "an empty list is an answer")
}
