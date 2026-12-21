package stalker

import (
	"errors"
	"fmt"
)

// Kind is everything that can go wrong talking to a portal, as the UI needs to
// tell it apart. Each has its own message.
type Kind int

const (
	// PortalNotFound: no endpoint answered the handshake.
	PortalNotFound Kind = iota + 1
	// MacNotRegistered: the portal does not know, or has blocked, this MAC.
	MacNotRegistered
	// AccountExpired: the portal says the subscription has run out.
	AccountExpired
	// NotOffered: the portal took this box, logged in afresh, and still sent
	// nothing back: it has nothing for the request (a section it does not run,
	// say), which is not the MAC's fault.
	NotOffered
	// DeviceMismatch: the portal knows the MAC but has it tied to another box:
	// the serial number, device IDs or signature sent are not the ones it
	// registered. Detail is the portal's own reason.
	DeviceMismatch
	// NoStream: the portal would not give a link for this one channel or
	// title: "nothing_to_play" and the like, its own word in Detail.
	NoStream
	// TooManyConnections: the account is streaming on as many devices as it may.
	TooManyConnections
	// HTTP: the portal answered with a status that is not success; Code has it.
	HTTP
	// Network: no answer arrived at all; Err has why.
	Network
	// Malformed: the portal answered with something that could not be read.
	Malformed
)

var kindNames = map[Kind]string{
	PortalNotFound:     "portal_not_found",
	MacNotRegistered:   "mac_not_registered",
	AccountExpired:     "account_expired",
	NotOffered:         "not_offered",
	DeviceMismatch:     "device_mismatch",
	NoStream:           "no_stream",
	TooManyConnections: "too_many_connections",
	HTTP:               "http",
	Network:            "network",
	Malformed:          "malformed",
}

// String is the kind's name on the wire: "mac_not_registered".
func (k Kind) String() string {
	if n, ok := kindNames[k]; ok {
		return n
	}
	return fmt.Sprintf("kind(%d)", int(k))
}

// Error is a portal's failure. Every method of Portal that fails for the
// portal's or the network's reasons returns one (read it with AsError); a
// cancelled context comes back as the context's own error.
type Error struct {
	Kind Kind
	// Code is the HTTP status, for Kind HTTP.
	Code int
	// Detail is the portal's own word (DeviceMismatch, NoStream) or what could
	// not be read (Malformed).
	Detail string
	// Err is the network's error, for Kind Network.
	Err error
}

func (e *Error) Error() string {
	switch {
	case e.Kind == HTTP:
		return fmt.Sprintf("portal: http %d", e.Code)
	case e.Kind == Network && e.Err != nil:
		return "portal: network: " + e.Err.Error()
	case e.Detail != "":
		return "portal: " + e.Kind.String() + ": " + e.Detail
	}
	return "portal: " + e.Kind.String()
}

func (e *Error) Unwrap() error { return e.Err }

// AsError gives the portal's failure in err, or nil if err is none of ours.
func AsError(err error) *Error {
	var e *Error
	if errors.As(err, &e) {
		return e
	}
	return nil
}

// IsKind reports whether err is a portal failure of kind k.
func IsKind(err error, k Kind) bool {
	e := AsError(err)
	return e != nil && e.Kind == k
}

func fail(k Kind) *Error                 { return &Error{Kind: k} }
func failDetail(k Kind, d string) *Error { return &Error{Kind: k, Detail: d} }
func malformed(detail string) *Error     { return &Error{Kind: Malformed, Detail: detail} }
func httpError(code int) *Error          { return &Error{Kind: HTTP, Code: code} }
func networkError(err error) *Error      { return &Error{Kind: Network, Err: err} }
