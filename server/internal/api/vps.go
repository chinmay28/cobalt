package api

import (
	"errors"
	"net/http"

	"rsc.io/qr"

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
//	PUT    /api/vps/on            {on}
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
