package api

import (
	"crypto/rand"
	"crypto/subtle"
	"encoding/base64"
	"net/http"
	"net/url"
	"sync"
	"time"
)

// sameOrigin refuses requests that change something and come from another
// site's page. A browser on the network that has this server's page open also
// has every other page it visits, and any of them can post to an address on
// the LAN; none of them can make the browser send our own Origin.
func sameOrigin(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.Method {
		case http.MethodGet, http.MethodHead, http.MethodOptions:
		default:
			if origin := r.Header.Get("Origin"); origin != "" {
				u, err := url.Parse(origin)
				if err != nil || u.Host != r.Host {
					fail(w, http.StatusForbidden, "CROSS_ORIGIN", "this request came from another site's page")
					return
				}
			}
		}
		next.ServeHTTP(w, r)
	})
}

// The password, when the server was given one.
//
// A session is a random token in a cookie, held in memory: restarting the
// server signs everyone out. Wrong passwords are counted for the whole server,
// not per caller: on a home network the callers are few, and a count that can
// be dodged by changing address is no count.

const (
	sessionCookie = "cobalt_session"
	sessionFor    = 30 * 24 * time.Hour
	// maxFailures wrong passwords are allowed in failureWindow; after that
	// every try is refused until the window has moved on.
	maxFailures   = 10
	failureWindow = 5 * time.Minute
)

type logins struct {
	mu       sync.Mutex
	sessions map[string]time.Time // token → when it lapses
	failures []time.Time
	now      func() time.Time
}

func newLogins() *logins {
	return &logins{sessions: map[string]time.Time{}, now: time.Now}
}

func (l *logins) valid(r *http.Request) bool {
	c, err := r.Cookie(sessionCookie)
	if err != nil {
		return false
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	until, ok := l.sessions[c.Value]
	if !ok || l.now().After(until) {
		delete(l.sessions, c.Value)
		return false
	}
	// Used: good for another month.
	l.sessions[c.Value] = l.now().Add(sessionFor)
	return true
}

// throttled reports whether too many wrong passwords have been tried lately.
func (l *logins) throttled() bool {
	l.mu.Lock()
	defer l.mu.Unlock()
	cut := l.now().Add(-failureWindow)
	kept := l.failures[:0]
	for _, at := range l.failures {
		if at.After(cut) {
			kept = append(kept, at)
		}
	}
	l.failures = kept
	return len(l.failures) >= maxFailures
}

func (l *logins) failed() {
	l.mu.Lock()
	defer l.mu.Unlock()
	l.failures = append(l.failures, l.now())
}

func (l *logins) start() string {
	b := make([]byte, 32)
	if _, err := rand.Read(b); err != nil {
		panic("api: no randomness: " + err.Error())
	}
	token := base64.RawURLEncoding.EncodeToString(b)
	l.mu.Lock()
	defer l.mu.Unlock()
	l.sessions[token] = l.now().Add(sessionFor)
	return token
}

func (l *logins) end(r *http.Request) {
	if c, err := r.Cookie(sessionCookie); err == nil {
		l.mu.Lock()
		delete(l.sessions, c.Value)
		l.mu.Unlock()
	}
}

// requireLogin lets a request through if the server has no password, or the
// caller has given it.
func (s *Server) requireLogin(next http.HandlerFunc) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if s.Password != "" && !s.sessions.valid(r) {
			fail(w, http.StatusUnauthorized, "PASSWORD_REQUIRED", "this server wants its password first")
			return
		}
		next(w, r)
	})
}

func (s *Server) login(w http.ResponseWriter, r *http.Request) {
	var body struct {
		Password string `json:"password"`
	}
	if !read(w, r, &body) {
		return
	}
	if s.Password == "" {
		w.WriteHeader(http.StatusNoContent)
		return
	}
	if s.sessions.throttled() {
		w.Header().Set("Retry-After", "300")
		fail(w, http.StatusTooManyRequests, "TOO_MANY_TRIES", "too many wrong passwords; try again in a few minutes")
		return
	}
	if subtle.ConstantTimeCompare([]byte(body.Password), []byte(s.Password)) != 1 {
		s.sessions.failed()
		fail(w, http.StatusUnauthorized, "WRONG_PASSWORD", "that is not the password")
		return
	}
	http.SetCookie(w, &http.Cookie{
		Name:     sessionCookie,
		Value:    s.sessions.start(),
		Path:     "/",
		MaxAge:   int(sessionFor / time.Second),
		HttpOnly: true,
		Secure:   r.TLS != nil || r.Header.Get("X-Forwarded-Proto") == "https",
		SameSite: http.SameSiteStrictMode,
	})
	w.WriteHeader(http.StatusNoContent)
}

func (s *Server) logout(w http.ResponseWriter, r *http.Request) {
	s.sessions.end(r)
	http.SetCookie(w, &http.Cookie{Name: sessionCookie, Path: "/", MaxAge: -1, HttpOnly: true, SameSite: http.SameSiteStrictMode})
	w.WriteHeader(http.StatusNoContent)
}
