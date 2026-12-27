package webdav

import (
	"errors"
	"fmt"
	"strings"
)

// Kind is everything a share can say no with, as a person needs to tell it
// apart. Its value is the code the page is sent: "WRONG_PASSWORD".
type Kind string

const (
	// Unreachable: nothing answered: the wrong address, the server off, the
	// network gone. Err has why.
	Unreachable Kind = "UNREACHABLE"
	// WrongPassword: the share did not take the password.
	WrongPassword Kind = "WRONG_PASSWORD"
	// NotWebDAV: something answered, and it is not a WebDAV share.
	NotWebDAV Kind = "NOT_WEBDAV"
	// NoParts: a WebDAV share that does not take a file in parts.
	NoParts Kind = "NO_PARTS"
	// NoFolder: the folder a file is bound for is not there, and could not be
	// made.
	NoFolder Kind = "NO_FOLDER"
	// Locked: another program holds a lock on the file.
	Locked Kind = "LOCKED"
	// TooLarge: the part, or the whole file, is more than the share takes.
	TooLarge Kind = "TOO_LARGE"
	// Busy: the share is taking as many files in parts as it will at once.
	Busy Kind = "BUSY"
	// Full: there is no room left for the file.
	Full Kind = "FULL"
	// Denied: the place is there, and may not be written to.
	Denied Kind = "DENIED"
	// StoreFailed: every byte arrived and the share could not store the file.
	// Asking again tries again. Message is the share's own reason.
	StoreFailed Kind = "STORE_FAILED"
	// Refused: any other refusal. Code is the HTTP status and Message the
	// first line of the share's answer.
	Refused Kind = "REFUSED"
)

// Error is a share's failure. Every method of Client that fails for the
// share's or the network's reasons returns one (read it with AsError); a
// cancelled context comes back as the context's own error.
//
// Neither Error nor Text ever holds the share's password.
type Error struct {
	Kind Kind
	// Code is the HTTP status, for Kind Refused.
	Code int
	// Message is the share's own word, for StoreFailed and Refused.
	Message string
	// Err is the network's error, for Kind Unreachable.
	Err error
}

func (e *Error) Error() string {
	switch {
	case e.Kind == Unreachable && e.Err != nil:
		return "webdav: unreachable: " + e.Err.Error()
	case e.Kind == Refused && e.Message != "":
		return fmt.Sprintf("webdav: refused: http %d: %s", e.Code, e.Message)
	case e.Kind == Refused:
		return fmt.Sprintf("webdav: refused: http %d", e.Code)
	case e.Message != "":
		return "webdav: " + strings.ToLower(string(e.Kind)) + ": " + e.Message
	}
	return "webdav: " + strings.ToLower(string(e.Kind))
}

// Unwrap is the network's error, if that is what this is.
func (e *Error) Unwrap() error { return e.Err }

// Passing reports whether trying again later, unchanged, may work: nothing
// answered, the share was busy, it could not store the file this time, or it
// refused with a status that is the server's trouble (5xx, 408).
func (e *Error) Passing() bool {
	switch e.Kind {
	case Unreachable, Busy, StoreFailed:
		return true
	case Refused:
		return e.Code >= 500 || e.Code == 408
	}
	return false
}

// Text is one line a person can read. address is where files are saved: the
// share's address, or the folder's path.
func (e *Error) Text(address string) string {
	switch e.Kind {
	case Unreachable:
		return "The share did not answer at " + address
	case WrongPassword:
		return "The share's password was not accepted"
	case NotWebDAV:
		return address + " is not a WebDAV share"
	case NoParts:
		return "This server does not take a file in parts"
	case NoFolder:
		return "The folder at " + address + " is not there and could not be made"
	case Locked:
		return "The file is locked by another program"
	case TooLarge:
		return `The share refuses a file this large. On SAND, raise "Largest upload" in its machine settings.`
	case Busy:
		return "The share is already taking as many files as it will at once"
	case Full:
		return "There is no room left at " + address
	case Denied:
		return "Nothing may be written at " + address
	case StoreFailed:
		return "The file could not be stored: " + e.Message
	}
	switch {
	case e.Code == 0 && strings.TrimSpace(e.Message) != "":
		return "Saving to " + address + " failed: " + e.Message
	case strings.TrimSpace(e.Message) == "":
		return fmt.Sprintf("The share refused the request (%d)", e.Code)
	}
	return fmt.Sprintf("The share refused the request: %s (%d)", e.Message, e.Code)
}

// AsError gives the share's failure in err, or nil if err is none of ours.
func AsError(err error) *Error {
	var e *Error
	if errors.As(err, &e) {
		return e
	}
	return nil
}

// IsKind reports whether err is a share's failure of kind k.
func IsKind(err error, k Kind) bool {
	e := AsError(err)
	return e != nil && e.Kind == k
}

func fail(k Kind) *Error { return &Error{Kind: k} }

func refused(code int, message string) *Error {
	return &Error{Kind: Refused, Code: code, Message: message}
}
