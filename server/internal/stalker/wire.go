package stalker

import (
	"bytes"
	"encoding/json"
	"strconv"
	"strings"
)

// Reading what portals send. Portals disagree about types — an id is a number
// on one and a string on the next, a timestamp likewise — so nothing here is
// bound to a schema: each field is read for what it means, whatever its type.

// reply is one answer from the API, read as far as the envelope.
type reply struct {
	// unauthorized: the portal said, one way or another, that the token is no good.
	unauthorized bool
	// js is the payload of {"js": …}: a map, a slice, a string, a json.Number,
	// a bool or nil.
	js any
	// raw is the payload as it was sent, for the few readers that need the
	// portal's own order of keys.
	raw json.RawMessage
}

func readReply(code int, body []byte) (reply, error) {
	if code == 401 || code == 403 {
		return reply{unauthorized: true}, nil
	}
	if code < 200 || code > 299 {
		return reply{}, httpError(code)
	}
	text := bytes.TrimPrefix(bytes.TrimSpace(body), []byte("\xEF\xBB\xBF"))
	text = bytes.TrimSpace(text)
	// Some portals answer an expired token in plain text with a 200.
	if len(text) >= 20 && strings.EqualFold(string(text[:20]), "Authorization failed") {
		return reply{unauthorized: true}, nil
	}
	if !json.Valid(text) {
		return reply{}, malformed("not JSON: " + clip(string(text), 60))
	}
	var envelope map[string]json.RawMessage
	if err := json.Unmarshal(text, &envelope); err != nil || envelope == nil {
		return reply{}, malformed("no envelope")
	}
	raw, ok := envelope["js"]
	if !ok {
		return reply{js: nil}, nil
	}
	js, err := decode(raw)
	if err != nil {
		return reply{}, malformed("not JSON: " + clip(string(text), 60))
	}
	return reply{js: js, raw: raw}, nil
}

// decode reads JSON with numbers kept as they were written, so an id that is
// a number on this portal reads the same as one that is a string on the next.
func decode(raw []byte) (any, error) {
	d := json.NewDecoder(bytes.NewReader(raw))
	d.UseNumber()
	var v any
	if err := d.Decode(&v); err != nil {
		return nil, err
	}
	return v, nil
}

// emptyPayload reports an answer to an authenticated call that means "who are
// you?": no payload, or a bare empty string or false. An empty array is a real
// answer (a channel with no guide, say).
func emptyPayload(js any) bool {
	switch v := js.(type) {
	case nil:
		return true
	case string:
		return v == "" || v == "false"
	case bool:
		return !v
	}
	return false
}

func obj(v any) map[string]any {
	o, _ := v.(map[string]any)
	return o
}

func arr(v any) ([]any, bool) {
	a, ok := v.([]any)
	return a, ok
}

// primitive is a string, number or bool as text; false for anything else.
func primitive(v any) (string, bool) {
	switch p := v.(type) {
	case string:
		return p, true
	case json.Number:
		return p.String(), true
	case bool:
		return strconv.FormatBool(p), true
	}
	return "", false
}

// text is a field as text, whatever its JSON type; "" if absent, null or blank.
func text(o map[string]any, key string) string {
	s, ok := primitive(o[key])
	if !ok {
		return ""
	}
	return strings.TrimSpace(s)
}

func long(o map[string]any, key string) (int64, bool) {
	return parseLong(text(o, key))
}

func parseLong(s string) (int64, bool) {
	if s == "" {
		return 0, false
	}
	if n, err := strconv.ParseInt(s, 10, 64); err == nil {
		return n, true
	}
	if f, err := strconv.ParseFloat(s, 64); err == nil {
		return int64(f), true
	}
	return 0, false
}

func integer(o map[string]any, key string) (int, bool) {
	n, ok := long(o, key)
	if !ok || n < -1<<31 || n > 1<<31-1 {
		return 0, false
	}
	return int(n), true
}

// flag is a field that portals send as 1, "1" or true.
func flag(o map[string]any, key string) bool {
	t := strings.ToLower(text(o, key))
	return t == "1" || t == "true"
}

func clip(s string, n int) string {
	r := []rune(s)
	if len(r) <= n {
		return s
	}
	return string(r[:n])
}
