// Package signed makes addresses this server will fetch on a page's behalf,
// and recognises the ones it made.
//
// The server fetches what a browser cannot: a stream's segments, a channel's
// logo. An endpoint that fetched any address it was handed would be a way
// through this machine to whatever it can reach. So the page is only ever
// given tokens: an address, and proof that this server wrote it.
package signed

import (
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"strings"
)

// Signer signs with a key made when it was, and kept nowhere: tokens do not
// outlive the process, and no other process can make them.
type Signer struct{ key []byte }

// New is a Signer with a key of its own.
func New() *Signer {
	key := make([]byte, 32)
	if _, err := rand.Read(key); err != nil {
		panic("signed: no randomness: " + err.Error())
	}
	return &Signer{key: key}
}

// Token is value, readable by anyone, with proof that this Signer wrote it
// for scope. It is safe in a URL path. A token for one scope does not open
// another: a stream's token is no good on another stream.
func (s *Signer) Token(scope, value string) string {
	return base64.RawURLEncoding.EncodeToString([]byte(value)) + "." + s.mac(scope, value)
}

// Open reads a token; false unless this Signer made it for scope.
func (s *Signer) Open(scope, token string) (string, bool) {
	enc, sig, ok := strings.Cut(token, ".")
	if !ok {
		return "", false
	}
	raw, err := base64.RawURLEncoding.DecodeString(enc)
	if err != nil {
		return "", false
	}
	value := string(raw)
	if !hmac.Equal([]byte(sig), []byte(s.mac(scope, value))) {
		return "", false
	}
	return value, true
}

func (s *Signer) mac(scope, value string) string {
	m := hmac.New(sha256.New, s.key)
	m.Write([]byte(scope))
	m.Write([]byte{0})
	m.Write([]byte(value))
	return base64.RawURLEncoding.EncodeToString(m.Sum(nil)[:16])
}
