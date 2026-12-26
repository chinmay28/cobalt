package api

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"strings"

	"rsc.io/qr"

	"github.com/chinmay28/cobalt/server/internal/control"
	"github.com/chinmay28/cobalt/server/internal/tunnel"
	"github.com/chinmay28/cobalt/server/internal/vps"
)

// vpsRoutes is going by a VPS, over HTTP. Every answer that is not a failure
// or a picture is the vps.Status as it then is.
//
//	GET    /api/vps               how it stands, a setup under way included
//	PUT    /api/vps               {host, port, user}: the machine to set up; makes the key
//	DELETE /api/vps               go straight out again, and forget the machine and the key
//	GET    /api/vps/key.png       the public key as a QR code, for a television
//	POST   /api/vps/setup         the key has been added: do the rest
//	POST   /api/vps/setup/trust   {fingerprint}: yes, that is my machine
//	POST   /api/vps/setup/cancel  stop
//	PUT    /api/vps/on            {on}; 403 VPS_NOT_ALLOWED off, for a client that may not go straight
//	GET    /api/vps/portals       [{id, name, key}]: this server's portals, as a policy's rules name them
//	…      /api/vps/control/…     the VPS's /api/control/… (control.go), asked as this server, which is one client of it
func (s *Server) vpsRoutes(route func(pattern string, h http.HandlerFunc)) {
	answer := func(w http.ResponseWriter, err error) {
		var invalid *vps.Invalid
		switch {
		case err == nil:
			writeJSON(w, http.StatusOK, s.VPS.Status())
		case errors.As(err, &invalid):
			writeJSON(w, http.StatusUnprocessableEntity, failure{Error: "that is not a machine to sign in to", Code: "VPS_INVALID", Fields: invalid.Fields})
		case errors.Is(err, vps.ErrBusy):
			fail(w, http.StatusConflict, "VPS_BUSY", err.Error())
		case errors.Is(err, vps.ErrOn):
			fail(w, http.StatusConflict, "VPS_ON", err.Error())
		case errors.Is(err, vps.ErrNotAllowed):
			fail(w, http.StatusForbidden, "VPS_NOT_ALLOWED", err.Error())
		case errors.Is(err, vps.ErrNotReady):
			fail(w, http.StatusConflict, "VPS_NOT_READY", err.Error())
		default:
			s.log("vps: " + err.Error())
			fail(w, http.StatusInternalServerError, "INTERNAL", "something went wrong on the server")
		}
	}
	route("GET /api/vps", func(w http.ResponseWriter, r *http.Request) { answer(w, nil) })
	route("PUT /api/vps", func(w http.ResponseWriter, r *http.Request) {
		var to tunnel.Target
		if read(w, r, &to) {
			answer(w, s.VPS.Aim(to))
		}
	})
	route("DELETE /api/vps", func(w http.ResponseWriter, r *http.Request) { answer(w, s.VPS.Forget()) })
	route("POST /api/vps/setup", func(w http.ResponseWriter, r *http.Request) { answer(w, s.VPS.Setup()) })
	route("POST /api/vps/setup/cancel", func(w http.ResponseWriter, r *http.Request) {
		s.VPS.Cancel()
		answer(w, nil)
	})
	route("POST /api/vps/setup/trust", func(w http.ResponseWriter, r *http.Request) {
		var body struct{ Fingerprint string }
		if read(w, r, &body) {
			s.VPS.Trust(body.Fingerprint)
			answer(w, nil)
		}
	})
	route("PUT /api/vps/on", func(w http.ResponseWriter, r *http.Request) {
		var body struct{ On bool }
		if read(w, r, &body) {
			answer(w, s.VPS.SetOn(body.On))
		}
	})
	// Whatever the page asks of the VPS's Cobalt is asked by this server, as
	// the client it is there: the page never has the token.
	forward := func(w http.ResponseWriter, r *http.Request) {
		rest := r.PathValue("rest")
		if rest == "clients" && r.Method == http.MethodPost {
			fail(w, http.StatusNotFound, "NOT_FOUND", "no such endpoint")
			return
		}
		var body []byte
		if r.Method != http.MethodGet && r.Method != http.MethodDelete {
			var err error
			if body, err = io.ReadAll(http.MaxBytesReader(w, r.Body, 4<<20)); err != nil {
				fail(w, http.StatusRequestEntityTooLarge, "TOO_LARGE", "that is more than the server will pass on")
				return
			}
		}
		if r.URL.RawQuery != "" {
			rest += "?" + r.URL.RawQuery
		}
		status, said, err := s.VPS.Ask(r.Context(), r.Method, rest, body)
		switch {
		case errors.Is(err, vps.ErrUnreachable):
			fail(w, http.StatusServiceUnavailable, "CONTROL_UNREACHABLE", "the Cobalt on the VPS cannot be reached just now")
			return
		case err != nil:
			s.log("vps control: " + err.Error())
			fail(w, http.StatusBadGateway, "CONTROL_UNREACHABLE", "the Cobalt on the VPS did not answer")
			return
		case status == http.StatusNotFound && !json.Valid(said):
			fail(w, http.StatusNotFound, "NOT_FOUND", "no such endpoint")
			return
		}
		// What changes who is under what may have changed it for this client.
		if r.Method != http.MethodGet && status < 300 && !strings.HasPrefix(rest, "primary") {
			go s.VPS.Refresh(context.WithoutCancel(r.Context()))
		}
		if status == http.StatusNoContent {
			w.WriteHeader(status)
			return
		}
		w.Header().Set("Content-Type", "application/json; charset=utf-8")
		w.Header().Set("Cache-Control", "no-store")
		w.WriteHeader(status)
		w.Write(said)
	}
	// The portals set up here, by the key a policy's rules know them by.
	route("GET /api/vps/portals", func(w http.ResponseWriter, r *http.Request) {
		type portal struct {
			ID   string `json:"id"`
			Name string `json:"name"`
			Key  string `json:"key"`
		}
		out := []portal{}
		for _, p := range s.Store.List() {
			out = append(out, portal{p.ID, p.Name, control.PortalKey(p.PortalURL)})
		}
		writeJSON(w, http.StatusOK, out)
	})
	for _, method := range []string{"GET", "POST", "PUT", "DELETE"} {
		route(method+" /api/vps/control/{rest...}", forward)
	}
	route("GET /api/vps/key.png", func(w http.ResponseWriter, r *http.Request) {
		key := s.VPS.PublicKey()
		if key == "" {
			fail(w, http.StatusNotFound, "VPS_NOT_READY", "there is no key yet")
			return
		}
		code, err := qr.Encode(key, qr.M)
		if err != nil {
			answer(w, err)
			return
		}
		w.Header().Set("Content-Type", "image/png")
		w.Header().Set("Cache-Control", "no-store")
		w.Write(code.PNG())
	})
}
