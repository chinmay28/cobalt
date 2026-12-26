package api

import (
	"errors"
	"net/http"
	"strconv"
	"strings"

	"github.com/chinmay28/cobalt/server/internal/audit"
	"github.com/chinmay28/cobalt/server/internal/control"
)

// ClientHeader is how a client says which it is: its id, a space, its token.
const ClientHeader = "X-Cobalt-Client"

// controlRoutes is package control and package audit over HTTP: what the
// Cobalt on a VPS answers the clients that go by it. Each call but the first
// says which client it is from in ClientHeader.
//
//	POST   /api/control/clients          {name}: a new client; {id, token}, the token never to be had again
//	GET    /api/control/standing         how things stand for the caller (control.Standing)
//	POST   /api/control/primary          take the primary's part; the standing, or 409 PRIMARY_HELD
//	DELETE /api/control/primary          give it up; the standing
//	POST   /api/control/audit            {entries}: what the caller played
//
// And for the primary alone, or for every client while nobody is the
// primary; 403 NOT_PRIMARY for anyone else:
//
//	GET    /api/control/clients          every client
//	PUT    /api/control/clients/{id}     {policy} and/or {direct}: what it is under, whether it may go straight
//	DELETE /api/control/clients/{id}     forget it
//	GET    /api/control/policies         the policies
//	POST   /api/control/policies         a new one (control.Policy); the policy as kept
//	PUT    /api/control/policies/{id}    change one
//	DELETE /api/control/policies/{id}    forget one
//	GET    /api/control/audit?client=&before=&limit=   {entries, next}: what was played, newest first
func (s *Server) controlRoutes(route func(pattern string, h http.HandlerFunc)) {
	failed := func(w http.ResponseWriter, err error) {
		switch {
		case errors.Is(err, control.ErrUnknown):
			fail(w, http.StatusUnauthorized, "NO_SUCH_CLIENT", "which client is this?")
		case errors.Is(err, control.ErrHeld):
			fail(w, http.StatusConflict, "PRIMARY_HELD", err.Error())
		case errors.Is(err, control.ErrNotPrimary):
			fail(w, http.StatusForbidden, "NOT_PRIMARY", "only the primary client may do that")
		case errors.Is(err, control.ErrNotFound):
			fail(w, http.StatusNotFound, "NOT_FOUND", "no such policy or client")
		case errors.Is(err, control.ErrInvalid):
			fail(w, http.StatusUnprocessableEntity, "INVALID_POLICY", "a policy needs a name")
		case errors.Is(err, control.ErrFull):
			fail(w, http.StatusInsufficientStorage, "TOO_LARGE", "there are as many as will be kept")
		default:
			s.log("control: " + err.Error())
			fail(w, http.StatusInternalServerError, "INTERNAL", "something went wrong on the server")
		}
	}
	// as runs h for the client the request says it is from.
	as := func(h func(w http.ResponseWriter, r *http.Request, client string)) http.HandlerFunc {
		return func(w http.ResponseWriter, r *http.Request) {
			id, token, _ := strings.Cut(r.Header.Get(ClientHeader), " ")
			c, err := s.Control.Auth(id, token)
			if err != nil {
				failed(w, err)
				return
			}
			h(w, r, c.ID)
		}
	}
	standing := func(w http.ResponseWriter, client string, err error) {
		if err == nil {
			var at control.Standing
			if at, err = s.Control.Standing(client); err == nil {
				writeJSON(w, http.StatusOK, at)
				return
			}
		}
		failed(w, err)
	}
	done := func(w http.ResponseWriter, err error) {
		if err != nil {
			failed(w, err)
			return
		}
		w.WriteHeader(http.StatusNoContent)
	}

	route("POST /api/control/clients", func(w http.ResponseWriter, r *http.Request) {
		var body struct{ Name string }
		if !read(w, r, &body) {
			return
		}
		c, token, err := s.Control.Register(body.Name)
		if err != nil {
			failed(w, err)
			return
		}
		writeJSON(w, http.StatusCreated, map[string]string{"id": c.ID, "token": token})
	})
	route("GET /api/control/standing", as(func(w http.ResponseWriter, r *http.Request, client string) {
		standing(w, client, nil)
	}))
	route("POST /api/control/primary", as(func(w http.ResponseWriter, r *http.Request, client string) {
		standing(w, client, s.Control.Claim(client))
	}))
	route("DELETE /api/control/primary", as(func(w http.ResponseWriter, r *http.Request, client string) {
		standing(w, client, s.Control.Resign(client))
	}))

	route("GET /api/control/clients", as(func(w http.ResponseWriter, r *http.Request, client string) {
		list, err := s.Control.Clients(client)
		if err != nil {
			failed(w, err)
			return
		}
		writeJSON(w, http.StatusOK, list)
	}))
	route("PUT /api/control/clients/{id}", as(func(w http.ResponseWriter, r *http.Request, client string) {
		var body struct {
			Policy *string `json:"policy"`
			Direct *bool   `json:"direct"`
		}
		if !read(w, r, &body) {
			return
		}
		var err error
		if body.Policy != nil {
			err = s.Control.Assign(client, r.PathValue("id"), *body.Policy)
		}
		if err == nil && body.Direct != nil {
			err = s.Control.AllowDirect(client, r.PathValue("id"), *body.Direct)
		}
		done(w, err)
	}))
	route("DELETE /api/control/clients/{id}", as(func(w http.ResponseWriter, r *http.Request, client string) {
		done(w, s.Control.Remove(client, r.PathValue("id")))
	}))

	route("GET /api/control/policies", as(func(w http.ResponseWriter, r *http.Request, client string) {
		list, err := s.Control.Policies(client)
		if err != nil {
			failed(w, err)
			return
		}
		writeJSON(w, http.StatusOK, list)
	}))
	put := func(w http.ResponseWriter, r *http.Request, client, id string) {
		var p control.Policy
		if !read(w, r, &p) {
			return
		}
		if id == "" && p.ID != "" {
			p.ID = ""
		} else if id != "" {
			p.ID = id
		}
		kept, err := s.Control.PutPolicy(client, p)
		if err != nil {
			failed(w, err)
			return
		}
		writeJSON(w, http.StatusOK, kept)
	}
	route("POST /api/control/policies", as(func(w http.ResponseWriter, r *http.Request, client string) {
		put(w, r, client, "")
	}))
	route("PUT /api/control/policies/{id}", as(func(w http.ResponseWriter, r *http.Request, client string) {
		put(w, r, client, r.PathValue("id"))
	}))
	route("DELETE /api/control/policies/{id}", as(func(w http.ResponseWriter, r *http.Request, client string) {
		done(w, s.Control.DeletePolicy(client, r.PathValue("id")))
	}))

	route("POST /api/control/audit", as(func(w http.ResponseWriter, r *http.Request, client string) {
		var body struct {
			Entries []audit.Entry `json:"entries"`
		}
		if !read(w, r, &body) {
			return
		}
		if len(body.Entries) > audit.MaxPage {
			body.Entries = body.Entries[:audit.MaxPage]
		}
		kept, err := s.Audit.Add(client, body.Entries)
		if err == nil && kept > 0 {
			// Watching is what holds the primary's part.
			newest := body.Entries[0].At
			for _, e := range body.Entries {
				if e.At.After(newest) {
					newest = e.At
				}
			}
			if now := s.Audit.Time(); newest.IsZero() || newest.After(now) {
				newest = now
			}
			err = s.Control.Accessed(client, newest)
		}
		done(w, err)
	}))
	route("GET /api/control/audit", as(func(w http.ResponseWriter, r *http.Request, client string) {
		if !s.Control.InCharge(client) {
			failed(w, control.ErrNotPrimary)
			return
		}
		q := r.URL.Query()
		before, _ := strconv.ParseInt(q.Get("before"), 10, 64)
		limit, _ := strconv.Atoi(q.Get("limit"))
		if limit < 1 {
			limit = 50
		}
		entries, next := s.Audit.Page(q.Get("client"), before, limit)
		names := s.Control.Names()
		for i := range entries {
			entries[i].ClientName = names[entries[i].Client]
		}
		writeJSON(w, http.StatusOK, map[string]any{"entries": entries, "next": next})
	}))
}
